package com.snail.platform.function.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 职责:忘记密码-发送邮箱验证码请求契约——邮箱 + 图形验证码(发送前的人机闸,复用取码接口)。
 * 上游:忘记密码页邮箱通道;下游:ForgotPasswordService 发送链。
 */
@Schema(description = "忘记密码-发送邮箱验证码请求")
public record ForgotPasswordEmailCodeRequest(

        @Schema(description = "邮箱", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入邮箱")
        @Email(message = "邮箱格式不正确")
        @Size(max = 50, message = "邮箱过长")
        String email,

        @Schema(description = "图形验证码键,来自验证码接口", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "缺少验证码键")
        String captchaKey,

        @Schema(description = "图形验证码字符", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入验证码")
        @Size(max = 8, message = "验证码过长")
        String captchaCode) {
}
