package com.snail.platform.function.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 职责:忘记密码-重置密码请求契约——通道(phone/email)+ 目标(手机号/邮箱)+ 验证码 + 新口令。
 * 上游:忘记密码页提交步;下游:ForgotPasswordService 重置链。
 * 口令强度不在 DTO 层判:PasswordPolicy 是唯一裁决,DTO 的 @Size 只做同区间兜底。
 */
@Schema(description = "忘记密码-重置密码请求")
public record ForgotPasswordResetRequest(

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
        String code,

        @Schema(description = "新口令明文,服务端只做强度校验与 BCrypt 落库,不落日志", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入新密码")
        @Size(max = 64, message = "密码过长")
        String newPassword,

        @Schema(description = "确认新口令,必须与 newPassword 一致", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请再次输入新密码")
        @Size(max = 64, message = "密码过长")
        String confirmPassword) {
}
