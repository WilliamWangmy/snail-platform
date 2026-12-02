package com.snail.platform.function.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 职责:忘记密码-验证码预检请求契约(两步式找回的第一步)——通道 + 目标 + 验证码。
 * 预检只比对不核销,通过后前端才展示设置新密码界面;码的真正核销在第二步重置时发生。
 * 上游:忘记密码页"下一步"提交;下游:ForgotPasswordService.verifyCode。
 */
@Schema(description = "忘记密码-验证码预检请求")
public record ForgotPasswordVerifyRequest(

        @Schema(description = "找回通道:phone(手机号)/email(邮箱)", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请选择找回方式")
        @Pattern(regexp = "phone|email", message = "找回方式不正确")
        String channel,

        @Schema(description = "找回目标:channel=phone 时为手机号,channel=email 时为邮箱", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入手机号或邮箱")
        @Size(max = 50, message = "手机号或邮箱过长")
        String target,

        @Schema(description = "收到的验证码", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入验证码")
        @Size(max = 8, message = "验证码过长")
        String code) {
}
