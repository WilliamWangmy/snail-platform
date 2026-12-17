package com.snail.platform.function.payment.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 职责:移动端发起支付入参——channelCode 与 terminal 均白名单校验。
 */
public record MobilePayRequest(
        @NotBlank(message = "支付渠道不能为空")
        String channelCode, // 渠道代码,必填

        @NotBlank(message = "支付端不能为空")
        String terminal) { // 端形态 H5/MINIAPP/APP,必填
}
