package com.snail.platform.function.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 职责:注册-发送手机验证码请求契约——手机号 + 图形验证码(发送前的人机闸,复用取码接口)。
 * 发码不预检手机号是否已注册:对外一律按"已发送"响应,注册提交步才做占用校验,不给免登录的枚举口。
 * 上游:注册页;下游:RegisterService 发送链。
 */
@Schema(description = "注册-发送手机验证码请求")
public record RegisterSmsCodeRequest(

        @Schema(description = "手机号", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入手机号")
        @Pattern(regexp = "1\\d{10}", message = "手机号格式不正确")
        String phone,

        @Schema(description = "图形验证码键,来自验证码接口", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "缺少验证码键")
        String captchaKey,

        @Schema(description = "图形验证码字符", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入验证码")
        @Size(max = 8, message = "验证码过长")
        String captchaCode) {
}
