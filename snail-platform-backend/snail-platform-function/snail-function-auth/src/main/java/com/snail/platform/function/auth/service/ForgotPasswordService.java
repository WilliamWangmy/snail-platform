package com.snail.platform.function.auth.service;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.web.ClientIpResolver;
import com.snail.platform.framework.redis.SnailRateGuard;
import com.snail.platform.function.auth.SnailAuthProperties;
import com.snail.platform.function.auth.dto.ForgotPasswordEmailCodeRequest;
import com.snail.platform.function.auth.dto.ForgotPasswordResetRequest;
import com.snail.platform.function.auth.dto.ForgotPasswordSmsCodeRequest;
import com.snail.platform.function.auth.dto.ForgotPasswordVerifyRequest;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.api.MailPort;
import com.snail.platform.function.external.api.SmsPort;
import com.snail.platform.function.system.support.CacheEvictor;
import com.snail.platform.function.system.user.entity.SysUser;
import com.snail.platform.function.system.user.mapper.SysUserMapper;
import com.snail.platform.function.system.user.service.PasswordPolicy;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:忘记密码自助找回链——手机号通道(短信码)与邮箱通道(邮件码)发码 + 验码重置。
 * 发码侧防枚举(B1-04 同源口径):手机号/邮箱无论是否命中账号,对外一律按"已发送"响应,
 * 通道缺席或网关报错只进服务端日志;命中与否的差异不进响应。
 * 重置侧在验证码核销(GETDEL 一次一用)之后才定位账号,此后的拒绝文案可携带真实原因
 * (查无绑定/一绑多号)——持有验证码即已证明对该手机号/邮箱的控制权,不构成枚举面。
 * 重置动作与 UserService.resetPassword/ProfileService 改密同口径:PasswordPolicy 强度闸 →
 * BCrypt 落库 → password_modify_time 刷为当前 → token_version+1 吊销全部存量会话 → 点清 userSession。
 * 定位与定点写都无登录态:按目标跨租户查询走 withoutTenant 窄窗口,定点更新走 asTenant 窄窗口
 * (拦截器注入目标租户条件),与登录链的旁路先例同一形态。
 * 上游:AuthController 忘记密码四端点;下游:sys_user 读写、CaptchaService/SmsCaptchaService/
 * MailCaptchaService、SmsPort/MailPort 出站网关、CacheEvictor。
 */
@Service
public class ForgotPasswordService {

    private static final Logger log = LoggerFactory.getLogger(ForgotPasswordService.class);

    /** 重置尝试限流键前缀:按 IP 计账 */
    private static final String RESET_RATE_PREFIX = "snail:auth:pwreset:";

    /** 重置尝试限流:同 IP 每小时 10 次,按尝试计账——验证码本身一次一用,这层只防高频试探 */
    private static final int RESET_LIMIT_PER_WINDOW = 10;
    private static final Duration RESET_RATE_WINDOW = Duration.ofHours(1);

    /** 找回通道:手机号 */
    private static final String CHANNEL_PHONE = "phone";

    /** 找回通道:邮箱 */
    private static final String CHANNEL_EMAIL = "email";

    /** 一绑多号时的统一引导文案:验证码已验真才可达,可透传真实原因 */
    private static final String MULTI_MATCH_MESSAGE = "该手机号/邮箱绑定了多个账号,请联系管理员处理";

    /** 用户表读写:发码定位与重置写 */
    private final SysUserMapper userMapper;

    /** 图形验证码:发码前的人机闸 */
    private final CaptchaService captchaService;

    /** 短信验证码:生成/核销/发送限流 */
    private final SmsCaptchaService smsCaptchaService;

    /** 邮件验证码:生成/核销/发送限流 */
    private final MailCaptchaService mailCaptchaService;

    /** 短信出站网关,缺席时运行期降级(不实际发送,对外仍按已发送) */
    private final ObjectProvider<SmsPort> smsPortProvider;

    /** 邮件出站网关,缺席时运行期降级(不实际发送,对外仍按已发送) */
    private final ObjectProvider<MailPort> mailPortProvider;

    /** 通用计数锁定器:重置尝试限流 */
    private final SnailRateGuard rateGuard;

    /** 功能总开关,灰度/回滚用;false 时三端点统一报"功能未开放" */
    private final boolean forgotPasswordEnabled;

    /** 阿里云报备通过的验证码模板编码:找回验证码与登录验证码共用一套模板,mock 通道忽略 */
    private final String smsTemplateCode;

    /** 客户端 IP 单点:人机闸与限流按它分键,口径与登录链一致(B1-03) */
    private final ClientIpResolver clientIp;

    /** 会话快照点清出口:改密吊销令牌后点清 userSession,防旧快照回填 */
    private final CacheEvictor cacheEvictor;

    public ForgotPasswordService(SysUserMapper userMapper, CaptchaService captchaService,
                                 SmsCaptchaService smsCaptchaService, MailCaptchaService mailCaptchaService,
                                 ObjectProvider<SmsPort> smsPortProvider, ObjectProvider<MailPort> mailPortProvider,
                                 SnailRateGuard rateGuard,
                                 SnailAuthProperties authProps, ClientIpResolver clientIp, CacheEvictor cacheEvictor) {
        this.userMapper = userMapper;
        this.captchaService = captchaService;
        this.smsCaptchaService = smsCaptchaService;
        this.mailCaptchaService = mailCaptchaService;
        this.smsPortProvider = smsPortProvider;
        this.mailPortProvider = mailPortProvider;
        this.rateGuard = rateGuard;
        this.forgotPasswordEnabled = authProps.getForgotPassword().isEnabled();
        this.smsTemplateCode = StrUtil.nullToEmpty(authProps.getSmsLogin().getLoginTemplateCode());
        this.clientIp = clientIp;
        this.cacheEvictor = cacheEvictor;
    }

    /**
     * 发送找回密码手机验证码:人机闸 → 三道限流闸(按尝试计账)→ 跨租户定位(旁路窗口)→
     * 生成登记 → 网关发送。命中与否对外一律"已发送",未命中/通道缺席不实际发送只在服务端留痕。
     */
    public void sendSmsCode(ForgotPasswordSmsCodeRequest request, HttpServletRequest http) {
        requireEnabled();
        String phone = request.phone().trim();
        String ip = clientIp.resolve(http);
        captchaService.verify(ip, request.captchaKey(), request.captchaCode());
        smsCaptchaService.checkSendQuota(ip, phone);
        List<SysUser> hits = usersByTarget(CHANNEL_PHONE, phone);
        String code = smsCaptchaService.issue(phone, SmsCaptchaService.SCENE_RESET);
        SmsPort smsPort = smsPortProvider.getIfAvailable();
        if (hits.isEmpty() || smsPort == null || !smsPort.available()) {
            log.info("找回密码短信验证码未实际发送: 命中={}, 通道可用={}",
                    hits.size(), smsPort != null && smsPort.available());
            return;
        }
        try {
            smsPort.send(new SmsPort.SmsCommand(phone, smsTemplateCode, Map.of("code", code),
                    "auth", "forgot-password", null));
        } catch (ExternalCallException e) {
            log.warn("找回密码短信网关发送失败(对外仍按已发送,排查看 sys_external_call_log 的失败流水)", e);
        }
    }

    /**
     * 发送找回密码邮箱验证码:人机闸 → 三道限流闸 → 跨租户定位 → 生成登记 → SMTP 发送。
     * 响应口径与短信通道一致:命中与否对外一律"已发送"。
     */
    public void sendEmailCode(ForgotPasswordEmailCodeRequest request, HttpServletRequest http) {
        requireEnabled();
        String email = request.email().trim();
        String ip = clientIp.resolve(http);
        captchaService.verify(ip, request.captchaKey(), request.captchaCode());
        mailCaptchaService.checkSendQuota(ip, email);
        List<SysUser> hits = usersByTarget(CHANNEL_EMAIL, email);
        String code = mailCaptchaService.issue(email);
        MailPort mailPort = mailPortProvider.getIfAvailable();
        if (hits.isEmpty() || mailPort == null || !mailPort.available()) {
            log.info("找回密码邮件验证码未实际发送: 命中={}, 通道可用={}",
                    hits.size(), mailPort != null && mailPort.available());
            return;
        }
        try {
            mailPort.send(new MailPort.MailMessage("密码重置验证码",
                    "您的密码重置验证码为 " + code + ",5 分钟内有效。若非本人操作,请忽略本邮件。",
                    List.of(email), "auth", "forgot-password", null));
        } catch (ExternalCallException e) {
            log.warn("找回密码邮件发送失败(对外仍按已发送,排查看 sys_external_call_log 的失败流水)", e);
        }
    }

    /**
     * 第一步验码(只比对不核销):通过后前端才展示设置新密码界面。
     * 与重置共用同一重置限流闸与错码穷举计数;码的真正核销在第二步 reset(GETDEL 一次一用),
     * 用户在第二步停留期间码保持有效(TTL 5 分钟内),重试重置不需要重新取码。
     */
    public void verifyCode(ForgotPasswordVerifyRequest request, HttpServletRequest http) {
        requireEnabled();
        String ip = clientIp.resolve(http);
        checkResetQuota(ip);
        String target = request.target().trim();
        if (CHANNEL_PHONE.equals(request.channel())) {
            if (!target.matches("1\\d{10}")) {
                throw BizException.badRequest("手机号格式不正确");
            }
            smsCaptchaService.verifyPeek(ip, target, request.code(), SmsCaptchaService.SCENE_RESET);
        } else {
            mailCaptchaService.verifyPeek(ip, target, request.code());
        }
    }

    /**
     * 验码重置:重置尝试限流 → 验证码核销(通道各自 GETDEL 一次一用)→ 强度与一致性闸 →
     * 定位账号(旁路窗口)→ asTenant 窄窗口写库(BCrypt + 刷改密时间 + token_version+1)→ 点清快照。
     * 定位在核销之后:此后拒绝可携带真实原因,不构成枚举面;限流在核销之前消耗,失败不退额度。
     */
    @Transactional
    public void reset(ForgotPasswordResetRequest request, HttpServletRequest http) {
        requireEnabled();
        String ip = clientIp.resolve(http);
        checkResetQuota(ip);
        String target = request.target().trim();
        if (CHANNEL_PHONE.equals(request.channel())) {
            if (!target.matches("1\\d{10}")) {
                throw BizException.badRequest("手机号格式不正确");
            }
            smsCaptchaService.verify(ip, target, request.code(), SmsCaptchaService.SCENE_RESET);
        } else {
            mailCaptchaService.verify(ip, target, request.code());
        }
        PasswordPolicy.validate(request.newPassword());
        if (!request.newPassword().equals(request.confirmPassword())) {
            throw BizException.badRequest("两次输入的密码不一致");
        }
        List<SysUser> hits = usersByTarget(request.channel(), target);
        if (hits.isEmpty()) {
            throw BizException.badRequest("未找到绑定该手机号/邮箱的账号");
        }
        if (hits.size() > 1) {
            throw BizException.badRequest(MULTI_MATCH_MESSAGE);
        }
        SysUser user = hits.get(0);
        String newPassword = request.newPassword();
        // 定点写在目标租户身份下执行:拦截器注入目标租户条件,审计归属落对家(无登录态,asTenant 窄窗口)
        TenantContextHolder.asTenant(user.getTenantId(), () -> userMapper.update(new SysUser(),
                Wrappers.<SysUser>lambdaUpdate()
                        .set(SysUser::getPassword, BCrypt.hashpw(newPassword))
                        .set(SysUser::getPasswordModifyTime, LocalDateTime.now())
                        .setSql("token_version = token_version + 1")
                        .eq(SysUser::getUserId, user.getUserId())));
        cacheEvictor.evict("userSession", CacheEvictor.tenantKey(user.getTenantId(), user.getUserId()));
        log.info("忘记密码重置成功: userId={}, tenantId={}, channel={}",
                user.getUserId(), user.getTenantId(), request.channel());
    }

    /** 功能总开关:灰度/回滚用,关闭时三端点同文案 */
    private void requireEnabled() {
        if (!forgotPasswordEnabled) {
            throw BizException.badRequest("功能未开放");
        }
    }

    /** 重置尝试限流:按尝试计账(进方法即记),超限统一文案 */
    private void checkResetQuota(String ip) {
        long count = rateGuard.record(RESET_RATE_PREFIX + ip, RESET_RATE_WINDOW);
        if (count > RESET_LIMIT_PER_WINDOW) {
            throw BizException.badRequest("操作过于频繁,请稍后再试");
        }
    }

    /** 按通道精确跨租户定位(无登录态,旁路窗口只覆盖这一条查询);user_id 升序,次序稳定 */
    private List<SysUser> usersByTarget(String channel, String target) {
        return TenantContextHolder.withoutTenant(() -> userMapper.selectList(
                Wrappers.<SysUser>lambdaQuery()
                        .eq(CHANNEL_PHONE.equals(channel), SysUser::getPhone, target)
                        .eq(CHANNEL_EMAIL.equals(channel), SysUser::getEmail, target)
                        .orderByAsc(SysUser::getUserId)));
    }
}
