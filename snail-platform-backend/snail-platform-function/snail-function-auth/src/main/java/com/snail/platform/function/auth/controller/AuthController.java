package com.snail.platform.function.auth.controller;

import com.snail.platform.framework.core.context.LoginUser;
import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.response.R;
import com.snail.platform.framework.core.web.ClientIpResolver;
import com.snail.platform.framework.security.authority.UserAuthorityProvider;
import com.snail.platform.function.auth.SnailAuthProperties;
import com.snail.platform.function.auth.dto.CaptchaVO;
import com.snail.platform.function.auth.dto.ForgotPasswordEmailCodeRequest;
import com.snail.platform.function.auth.dto.ForgotPasswordResetRequest;
import com.snail.platform.function.auth.dto.ForgotPasswordSmsCodeRequest;
import com.snail.platform.function.auth.dto.ForgotPasswordVerifyRequest;
import com.snail.platform.function.auth.dto.LoginOptionsVO;
import com.snail.platform.function.auth.dto.LoginRequest;
import com.snail.platform.function.auth.dto.LoginSuccessVO;
import com.snail.platform.function.auth.dto.LoginUserVO;
import com.snail.platform.function.auth.dto.RegisterRequest;
import com.snail.platform.function.auth.dto.RegisterSmsCodeRequest;
import com.snail.platform.function.auth.dto.SmsCaptchaRequest;
import com.snail.platform.function.auth.dto.SmsLoginRequest;
import com.snail.platform.function.auth.dto.SmsPickRequest;
import com.snail.platform.function.auth.dto.SsoCheckInRequest;
import com.snail.platform.function.auth.service.AuthService;
import com.snail.platform.function.auth.service.CaptchaService;
import com.snail.platform.function.auth.service.ForgotPasswordService;
import com.snail.platform.function.auth.service.RegisterService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职责:认证入口十二端点——取验证码、密码登录、发短信验证码、短信登录、多账号选择、
 * 查看当前身份(/me 兼作过滤器链的自检点)、登出,以及忘记密码三端点(手机/邮箱发码+重置)
 * 与开放注册两端点(发码+落库)。
 * 登出由服务端自增令牌版本,当前用户全部设备立即失效;本期仍不设 refresh token 与 jti 黑名单。
 * 上游:登录页(密码/手机号两个 tab)与全局登出入口;下游:CaptchaService、AuthService。
 */
@Tag(name = "认证")
@RestController
@RequestMapping("/system/auth")
public class AuthController {

    /** 验证码服务 */
    private final CaptchaService captchaService;

    /** 登录校验链 */
    private final AuthService authService;

    /** 忘记密码自助找回链:手机号/邮箱两通道发码与重置 */
    private final ForgotPasswordService forgotPasswordService;

    /** 开放注册链:发码与落库 */
    private final RegisterService registerService;

    /** 权限码端口,与认证过滤器同源同缓存 */
    private final UserAuthorityProvider authorityProvider;

    /** 客户端 IP 单点:验证码按 IP 限流,口径必须与登录链一致(B1-03) */
    private final ClientIpResolver clientIp;

    /** 认证域开关配置:options 端点在此读短信登录/忘记密码/注册三总开关 */
    private final SnailAuthProperties authProps;

    public AuthController(CaptchaService captchaService, AuthService authService,
                          ForgotPasswordService forgotPasswordService, RegisterService registerService,
                          UserAuthorityProvider authorityProvider, ClientIpResolver clientIp,
                          SnailAuthProperties authProps) {
        this.captchaService = captchaService;
        this.authService = authService;
        this.forgotPasswordService = forgotPasswordService;
        this.registerService = registerService;
        this.authorityProvider = authorityProvider;
        this.clientIp = clientIp;
        this.authProps = authProps;
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "登录页统一开关(短信登录/忘记密码/注册三总开关与第三方开放来源,false 即前端隐藏对应入口)")
    @GetMapping("/options")
    public R<LoginOptionsVO> options() {
        return R.ok(LoginOptionsVO.of(authProps, authService.oauthOptions()));
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "获取图形验证码")
    @GetMapping("/captcha")
    public R<CaptchaVO> captcha(HttpServletRequest http) {
        return R.ok(captchaService.generate(clientIp.resolve(http)));
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "账号密码+验证码登录")
    @PostMapping("/login")
    public R<LoginSuccessVO> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return R.ok(authService.login(request, http));
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "发送短信验证码(图形验证码前置,四道限流闸)")
    @PostMapping("/sms-captcha")
    public R<Void> sendSmsCaptcha(@Valid @RequestBody SmsCaptchaRequest request, HttpServletRequest http) {
        authService.sendSmsCaptcha(request, http);
        return R.ok(null);
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "短信验证码登录(多租户账号时返回 pickKey 候选列表,再调 /login-sms/pick)")
    @PostMapping("/login-sms")
    public R<Object> loginSms(@Valid @RequestBody SmsLoginRequest request, HttpServletRequest http) {
        // 出参两态:LoginSuccessVO(单账号,直接签发)或 LoginAccountsVO(多账号,含 pickKey 候选列表)
        return R.ok(authService.loginBySms(request, http));
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "多租户账号选择换令牌(仅多账号命中时)")
    @PostMapping("/login-sms/pick")
    public R<LoginSuccessVO> pickSmsAccount(@Valid @RequestBody SmsPickRequest request,
                                            HttpServletRequest http) {
        return R.ok(authService.pickSmsAccount(request, http));
    }

    // ==================== 忘记密码(手机号/邮箱自助找回) ====================

    @PreAuthorize("permitAll()")
    @Operation(summary = "忘记密码-发送手机验证码(图形验证码前置,命中与否一律按已发送响应)")
    @PostMapping("/forgot-password/sms-code")
    public R<Void> sendForgotPasswordSmsCode(@Valid @RequestBody ForgotPasswordSmsCodeRequest request,
                                             HttpServletRequest http) {
        forgotPasswordService.sendSmsCode(request, http);
        return R.ok(null);
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "忘记密码-发送邮箱验证码(图形验证码前置,命中与否一律按已发送响应)")
    @PostMapping("/forgot-password/email-code")
    public R<Void> sendForgotPasswordEmailCode(@Valid @RequestBody ForgotPasswordEmailCodeRequest request,
                                               HttpServletRequest http) {
        forgotPasswordService.sendEmailCode(request, http);
        return R.ok(null);
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "忘记密码-验证码预检(只比对不核销,通过后前端展示设置新密码步)")
    @PostMapping("/forgot-password/verify-code")
    public R<Void> verifyForgotPasswordCode(@Valid @RequestBody ForgotPasswordVerifyRequest request,
                                            HttpServletRequest http) {
        forgotPasswordService.verifyCode(request, http);
        return R.ok(null);
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "忘记密码-验码重置(验证码一次一用;成功后旧会话全部吊销)")
    @PostMapping("/forgot-password/reset")
    public R<Void> resetPassword(@Valid @RequestBody ForgotPasswordResetRequest request,
                                 HttpServletRequest http) {
        forgotPasswordService.reset(request, http);
        return R.ok(null);
    }

    // ==================== 开放注册(归属默认租户,免审核) ====================

    @PreAuthorize("permitAll()")
    @Operation(summary = "注册-发送手机验证码(图形验证码前置;不预检占用,不给免登录的枚举口)")
    @PostMapping("/register/sms-code")
    public R<Void> sendRegisterSmsCode(@Valid @RequestBody RegisterSmsCodeRequest request,
                                       HttpServletRequest http) {
        registerService.sendSmsCode(request, http);
        return R.ok(null);
    }

    @PreAuthorize("permitAll()")
    @Operation(summary = "用户注册(登录名自填+姓名+手机号短信核验+邮箱+自设密码;归属默认租户,注册即可登录)")
    @PostMapping("/register")
    public R<Void> register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        registerService.register(request, http);
        return R.ok(null);
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "登出(当前用户全部设备立即失效)")
    @PostMapping("/logout")
    public R<Void> logout() {
        authService.logout(LoginUserContextHolder.userId());
        return R.ok(null);
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "单点跳转签到(独立端以 ssotoken 落地后上报登录端,落 login_type=sso 日志)")
    @PostMapping("/sso")
    public R<Void> ssoCheckIn(@Valid @RequestBody SsoCheckInRequest request, HttpServletRequest http) {
        authService.ssoCheckIn(request, http);
        return R.ok(null);
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "当前登录人(身份+组织/租户名称+生效角色+租户五系统开通态)")
    @GetMapping("/me")
    public R<LoginUserVO> me() {
        LoginUser loginUser = LoginUserContextHolder.get();
        // 防御分支:认证通过的请求过滤器必已注入快照,这里兜住端口装配缺失等异常态
        if (loginUser == null) {
            throw BizException.unauthorized("未认证");
        }
        // tenantFeatures 实时查 sys_tenant(设计 v1.3 落点:me 组装在控制器,查询经 AuthService):
        // 不进 JWT、不进登录快照,开关改动对下一次 /me 即时生效,workflow/dashboard 守卫据此踢会话
        return R.ok(LoginUserVO.of(loginUser, authorityProvider.authoritiesOf(loginUser.userId()))
                .withTenantFeatures(authService.tenantFeaturesOf(loginUser.tenantId())));
    }
}
