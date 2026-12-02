package com.snail.platform.function.auth.dto;

import com.snail.platform.function.auth.SnailAuthProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 职责:登录页统一开关投影——短信登录、忘记密码、开放注册三个总开关与第三方开放来源,
 * 匿名端点 /system/auth/options 一次下发,登录页按值渲染入口(false 即隐藏对应入口),
 * 口径对齐第三方登录的"空数组即隐藏"先例。仅布尔与来源枚举,无用户数据,匿名可达同级 /captcha。
 * 上游:AuthController.options();下游:admin/mobile 登录页。
 */
@Schema(description = "登录页统一开关")
public record LoginOptionsVO(

        @Schema(description = "短信登录总开关,false 时登录页隐藏手机号 tab")
        boolean smsLoginEnabled,

        @Schema(description = "忘记密码总开关,false 时登录页隐藏'忘记密码?'入口,找回页拒绝渲染")
        boolean forgotPasswordEnabled,

        @Schema(description = "开放注册总开关,false 时登录页隐藏'注册新账号'入口,注册页拒绝渲染")
        boolean registerEnabled,

        @Schema(description = "开放的第三方登录来源(仅凭证齐备者),空数组即隐藏第三方入口行")
        List<String> oauthSources) {

    /** 由认证域配置组装;oauthSources 由调用方传入 AuthService.oauthOptions() 结果 */
    public static LoginOptionsVO of(SnailAuthProperties props, List<String> oauthSources) {
        return new LoginOptionsVO(
                props.getSmsLogin().isEnabled(),
                props.getForgotPassword().isEnabled(),
                props.getRegister().isEnabled(),
                oauthSources);
    }
}
