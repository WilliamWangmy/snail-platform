package com.snail.platform.function.auth.service;

import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.web.ClientIpResolver;
import com.snail.platform.function.auth.SnailAuthProperties;
import com.snail.platform.function.auth.dto.RegisterRequest;
import com.snail.platform.function.auth.dto.RegisterSmsCodeRequest;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.api.SmsPort;
import com.snail.platform.function.system.role.entity.SysRole;
import com.snail.platform.function.system.role.entity.SysUserRole;
import com.snail.platform.function.system.role.mapper.SysRoleMapper;
import com.snail.platform.function.system.role.mapper.SysUserRoleMapper;
import com.snail.platform.function.system.tenant.entity.SysTenant;
import com.snail.platform.function.system.tenant.mapper.SysTenantMapper;
import com.snail.platform.function.system.user.entity.SysUser;
import com.snail.platform.function.system.user.mapper.SysUserMapper;
import com.snail.platform.function.system.user.service.PasswordPolicy;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:开放注册链——发码(短信核验手机号归属)与注册落库两步。
 * 注册口径:登录名自填(全表唯一)、姓名/手机号/邮箱必填、口令自设(PasswordPolicy 唯一裁决)、
 * 归属默认租户(tenant_id=1,V1 种子 default)、挂默认租户根组织、分配默认租户普通角色(common)、
 * 状态直接正常——免审核,注册成功即可登录。
 * 发码防枚举(B1-04 同源口径):手机号是否已注册不进发码响应,占用校验在提交步做——
 * 注册本就是"探测后失败重试"的交互,提交步的占用文案是必要反馈,不构成额外泄露。
 * 邮箱按全局唯一收口:管理员建号链不查邮箱,但注册侧收紧——邮箱找回通道必须唯一命中,一绑多号会废掉邮箱通道。
 * 无登录态的写路径:租户上限判定与用户落库在 asTenant(默认租户)窄窗口执行(拦截器注入租户与审计归属),
 * 唯一性查重在 withoutTenant 窄窗口执行,与登录链旁路先例同一形态;sys_user_role/sys_tenant 是拦截器豁免表,直查直写。
 * 上游:AuthController 五端点中的两个;下游:sys_user/sys_user_role 写、sys_tenant/sys_role 读、
 * CaptchaService/SmsCaptchaService、SmsPort 出站网关。
 */
@Service
public class RegisterService {

    private static final Logger log = LoggerFactory.getLogger(RegisterService.class);

    /** 注册归属的默认租户:V1 种子 default 租户即 id=1,与 AuthService.PLATFORM_TENANT_ID 同源 */
    private static final long DEFAULT_TENANT_ID = 1L;

    /** 默认租户根组织:V1 种子 org_id=1(Snail),注册用户统一挂根,归属调整交管理员 */
    private static final long DEFAULT_ORG_ID = 1L;

    /** 默认角色编码:V1 种子「普通角色 common」,按 role_code 定位而非硬编码 role_id(防种子变动) */
    private static final String DEFAULT_ROLE_CODE = "common";

    /** 登录名口径,与 UserService/UserCreateRequest 同源 */
    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9_.@-]+");

    /** 用户表读写 */
    private final SysUserMapper userMapper;

    /** 角色表读:定位默认租户的 common 角色(sys_role 租户托管,查询须在租户窗口内) */
    private final SysRoleMapper roleMapper;

    /** 授权关系写:注册即授权一行(sys_user_role 豁免表) */
    private final SysUserRoleMapper userRoleMapper;

    /** 租户表读:状态/到期/admin 端开通与 accountLimit 判定(豁免表) */
    private final SysTenantMapper tenantMapper;

    /** 图形验证码:发码前的人机闸 */
    private final CaptchaService captchaService;

    /** 短信验证码:生成/核销/发送限流 */
    private final SmsCaptchaService smsCaptchaService;

    /** 短信出站网关,缺席时运行期降级(不实际发送,对外仍按已发送) */
    private final ObjectProvider<SmsPort> smsPortProvider;

    /** 功能总开关,灰度/回滚用;false 时两端点统一报"功能未开放" */
    private final boolean registerEnabled;

    /** 阿里云报备通过的验证码模板编码:注册核验码与登录验证码共用一套模板,mock 通道忽略 */
    private final String smsTemplateCode;

    /** 客户端 IP 单点:人机闸与限流按它分键,口径与登录链一致(B1-03) */
    private final ClientIpResolver clientIp;

    public RegisterService(SysUserMapper userMapper, SysRoleMapper roleMapper, SysUserRoleMapper userRoleMapper,
                           SysTenantMapper tenantMapper, CaptchaService captchaService,
                           SmsCaptchaService smsCaptchaService, ObjectProvider<SmsPort> smsPortProvider,
                           SnailAuthProperties authProps, ClientIpResolver clientIp) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.tenantMapper = tenantMapper;
        this.captchaService = captchaService;
        this.smsCaptchaService = smsCaptchaService;
        this.smsPortProvider = smsPortProvider;
        this.registerEnabled = authProps.getRegister().isEnabled();
        this.smsTemplateCode = authProps.getSmsLogin().getLoginTemplateCode() == null
                ? "" : authProps.getSmsLogin().getLoginTemplateCode();
        this.clientIp = clientIp;
    }

    /**
     * 发送注册手机验证码:人机闸 → 三道限流闸(按尝试计账)→ 生成登记 → 网关发送。
     * 不预检手机号占用:对外一律按"已发送",占用校验留给提交步,不给免登录的枚举口。
     */
    public void sendSmsCode(RegisterSmsCodeRequest request, HttpServletRequest http) {
        requireEnabled();
        String phone = request.phone().trim();
        String ip = clientIp.resolve(http);
        captchaService.verify(ip, request.captchaKey(), request.captchaCode());
        smsCaptchaService.checkSendQuota(ip, phone);
        String code = smsCaptchaService.issue(phone, SmsCaptchaService.SCENE_REGISTER);
        SmsPort smsPort = smsPortProvider.getIfAvailable();
        if (smsPort == null || !smsPort.available()) {
            log.info("注册短信验证码未实际发送: 通道可用={}", smsPort != null && smsPort.available());
            return;
        }
        try {
            smsPort.send(new SmsPort.SmsCommand(phone, smsTemplateCode, Map.of("code", code),
                    "auth", "register", null));
        } catch (ExternalCallException e) {
            log.warn("注册短信网关发送失败(对外仍按已发送,排查看 sys_external_call_log 的失败流水)", e);
        }
    }

    /**
     * 注册落库:短信码核销(手机号归属验真)→ 档案格式与强度闸 → 唯一性查重(旁路窗口)→
     * 租户准入与上限闸(锁行计数)→ asTenant 窗口落库 + 挂默认角色,单事务原子。
     * 校验次序刻意把短信码核销排在最后一步写库之前:格式/占用类失败不烧码,用户改一个字段即可重提;
     * 短信码一经核销即 GETDEL,与占用拒绝互不叠加。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void register(RegisterRequest request, HttpServletRequest http) {
        requireEnabled();
        String username = request.username().trim();
        String nickname = request.nickname().trim();
        String phone = request.phone().trim();
        String email = request.email().trim();
        String ip = clientIp.resolve(http);

        // 档案闸(全部是"改字段重提"可恢复的失败,排在烧码动作之前)
        requireUsernameShape(username);
        if (nickname.length() > 30) {
            throw BizException.badRequest("姓名过长");
        }
        requireEmailShape(email);
        PasswordPolicy.validate(request.password());
        if (!request.password().equals(request.confirmPassword())) {
            throw BizException.badRequest("两次输入的密码不一致");
        }

        // 唯一性闸:登录名全表终身占用、手机号默认租户内唯一、邮箱全局唯一(护住邮箱找回通道的唯一命中)
        requireUsernameAvailable(username);
        requirePhoneAvailableInDefaultTenant(phone);
        requireEmailAvailable(email);

        // 租户准入与上限闸:默认租户行锁 + 计数,与 UserService.checkAccountLimit 同一把尺
        checkDefaultTenantAdmission();

        // 短信码核销:确认请求方真实持有该手机号,之后才允许写库
        smsCaptchaService.verify(ip, phone, request.smsCode(), SmsCaptchaService.SCENE_REGISTER);

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setNickname(nickname);
        user.setPassword(BCrypt.hashpw(request.password()));
        // 改密时间即注册时刻:不为空,便于按口令年龄做定期改密提醒/强改策略
        user.setPasswordModifyTime(LocalDateTime.now());
        user.setEmail(email);
        user.setPhone(phone);
        user.setOrgId(DEFAULT_ORG_ID);
        user.setStatus(0);
        try {
            // 归属默认租户落库:asTenant 窄窗口让拦截器注入 tenant_id 与审计归属(无登录态,create_by 为空)
            TenantContextHolder.asTenant(DEFAULT_TENANT_ID, () -> userMapper.insert(user));
        } catch (DuplicateKeyException e) {
            // 登录名全表唯一键是最后一道闸:查重与插入之间的并发抢占由它兜住
            throw BizException.badRequest("登录名已存在");
        }
        grantDefaultRole(user.getUserId());
        log.info("用户注册成功: userId={}, username={}, tenantId={}", user.getUserId(), username, DEFAULT_TENANT_ID);
    }

    /** 功能总开关:灰度/回滚用,关闭时两端点同文案 */
    private void requireEnabled() {
        if (!registerEnabled) {
            throw BizException.badRequest("功能未开放");
        }
    }

    /** 登录名形态闸:3-30 位、字符集白名单,与 UserService.usernameProblem 同口径 */
    private void requireUsernameShape(String username) {
        if (username.length() < 3 || username.length() > 30) {
            throw BizException.badRequest("登录名长度需 3-30 位");
        }
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw BizException.badRequest("登录名只允许字母、数字、下划线、点、@、连字符");
        }
    }

    /** 邮箱形态闸:@Email 已在 DTO 拦格式,这里只补长度(与 sys_user.email 列宽 50 对齐) */
    private void requireEmailShape(String email) {
        if (email.length() > 50) {
            throw BizException.badRequest("邮箱过长");
        }
    }

    /** 登录名占用闸:withoutTenant 全表口径,deleted 行也算占用(唯一键终身占用),与建号查重同窗 */
    private void requireUsernameAvailable(String username) {
        Long count = TenantContextHolder.withoutTenant(() -> userMapper.selectCount(
                Wrappers.<SysUser>lambdaQuery().eq(SysUser::getUsername, username)));
        if (count != null && count > 0) {
            throw BizException.badRequest("登录名已存在");
        }
    }

    /** 手机号占用闸:默认租户内唯一(已删账号不占号,与 requirePhoneUniqueInTenant 同规);旁路窗口显式带租户条件 */
    private void requirePhoneAvailableInDefaultTenant(String phone) {
        Long count = TenantContextHolder.withoutTenant(() -> userMapper.selectCount(
                Wrappers.<SysUser>lambdaQuery()
                        .eq(SysUser::getPhone, phone)
                        .eq(SysUser::getTenantId, DEFAULT_TENANT_ID)));
        if (count != null && count > 0) {
            throw BizException.badRequest("该手机号已绑定账号");
        }
    }

    /** 邮箱占用闸:全局唯一——比管理员建号链更紧,邮箱找回通道必须唯一命中 */
    private void requireEmailAvailable(String email) {
        Long count = TenantContextHolder.withoutTenant(() -> userMapper.selectCount(
                Wrappers.<SysUser>lambdaQuery().eq(SysUser::getEmail, email)));
        if (count != null && count > 0) {
            throw BizException.badRequest("该邮箱已绑定账号");
        }
    }

    /**
     * 默认租户准入闸:租户存在且正常、未到期、admin 端开通(注册的账号登的是管理系统),
     * 再锁行计数 accountLimit(null 即不限)。任一不满足统一"注册暂未开放"——
     * 租户侧运营状态不对外区分,上限超了如实告知引导联系管理员。
     */
    private void checkDefaultTenantAdmission() {
        SysTenant tenant = tenantMapper.selectOne(Wrappers.<SysTenant>lambdaQuery()
                .eq(SysTenant::getTenantId, DEFAULT_TENANT_ID)
                .last("FOR UPDATE"));
        if (tenant == null || !Integer.valueOf(0).equals(tenant.getStatus())
                || !Integer.valueOf(1).equals(tenant.getAdminEnabled())) {
            throw BizException.badRequest("注册暂未开放,请联系管理员");
        }
        if (tenant.getExpireTime() != null && tenant.getExpireTime().isBefore(LocalDateTime.now())) {
            throw BizException.badRequest("注册暂未开放,请联系管理员");
        }
        if (tenant.getAccountLimit() != null) {
            Long current = TenantContextHolder.withoutTenant(() -> userMapper.selectCount(
                    Wrappers.<SysUser>lambdaQuery().eq(SysUser::getTenantId, DEFAULT_TENANT_ID)));
            if (current != null && current >= tenant.getAccountLimit()) {
                throw BizException.badRequest("账号数已达上限,请联系管理员");
            }
        }
    }

    /**
     * 注册即授权:挂默认租户的 common 角色。sys_user_role 是豁免表直写;
     * common 角色缺失(种子被清)只留 warn 不阻注册——账号本体已建成,授权可后补。
     */
    private void grantDefaultRole(Long userId) {
        SysRole role = TenantContextHolder.asTenant(DEFAULT_TENANT_ID, () -> roleMapper.selectOne(
                Wrappers.<SysRole>lambdaQuery()
                        .eq(SysRole::getRoleCode, DEFAULT_ROLE_CODE)
                        .last("LIMIT 1")));
        if (role == null) {
            log.warn("默认租户缺少 common 角色,注册账号未授权: userId={}", userId);
            return;
        }
        SysUserRole grant = new SysUserRole();
        grant.setUserId(userId);
        grant.setRoleId(role.getRoleId());
        userRoleMapper.insert(grant);
    }
}
