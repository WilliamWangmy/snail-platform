package com.snail.platform.function.payment.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 职责:移动端绑定微信小程序 openid 入参(code 取自 uni.login)。
 */
public record MobileOpenidBindRequest(
        @NotBlank(message = "微信授权 code 不能为空")
        String code) { // 微信 uni.login 临时 code,必填
}
