package com.snail.platform.function.payment.dto;

import com.snail.platform.function.external.api.ChannelCreateResult;

/**
 * 职责:移动端发起支付出参——渠道 + 端 + 载荷类型 + 对应拉起字段,前端适配层按载荷类型处理。
 */
public record PaymentLaunchVO(
        String channelCode, // 渠道代码
        String terminal, // 端形态
        String payloadType, // 载荷类型:H5_REDIRECT/ALIPAY_APP/WECHAT_APP/WECHAT_MINIAPP
        String payUrl, // H5 跳转支付地址,可空
        String orderStr, // 支付宝 App 支付 orderStr,可空
        String appId, // 微信 App/小程序 appId,可空
        String partnerId, // 微信 App 商户号,可空
        String prepayId, // 微信 App prepayId,可空
        String packageValue, // 微信小程序 package 值/App packageValue,可空
        String nonceStr, // 微信调起随机串,可空
        String timeStamp, // 微信调起时间戳(10位秒级),可空
        String signType, // 微信小程序签名类型 RSA,可空
        String paySign, // 微信小程序 paySign,可空
        String sign) { // 微信 App 调起签名 sign,可空

    /** 由 external 统一下单结果组装 */
    public static PaymentLaunchVO of(String channelCode, String terminal, ChannelCreateResult result) {
        return new PaymentLaunchVO(channelCode, terminal, result.payloadType(), result.payUrl(),
                result.orderStr(), result.appId(), result.partnerId(), result.prepayId(),
                result.packageValue(), result.nonceStr(), result.timeStamp(), result.signType(),
                result.paySign(), result.sign());
    }
}
