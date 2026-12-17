package com.snail.platform.function.payment.dto;

/**
 * 职责:移动端收银台可用渠道展示项(渠道代码 + 展示名)。
 */
public record AvailableChannelVO(
        String channelCode, // 渠道代码:ALIPAY/WECHAT
        String channelName) { // 渠道中文展示名
}
