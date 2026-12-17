package com.snail.platform.function.external.api;

/**
 * 职责:渠道下单统一出参——按 payloadType 携带对应拉起载荷,业务模块原样转给前端适配层。
 * 口径:字段命名与前端 PaymentLaunchVO/适配层契约一致;未使用字段为 null。
 */
public record ChannelCreateResult(
        /** 载荷类型:H5_REDIRECT/ALIPAY_APP/WECHAT_APP/WECHAT_MINIAPP */
        String payloadType,
        /** 载荷类型常量:H5 跳转支付地址 */
        String payUrl,
        /** 载荷类型常量:支付宝 App 支付 orderStr */
        String orderStr,
        /** 微信 App / 小程序 appId */
        String appId,
        /** 微信 App 商户号 */
        String partnerId,
        /** 微信 App prepayId */
        String prepayId,
        /** 微信小程序调起 package 值(prepay_id=...) / App packageValue */
        String packageValue,
        /** 微信小程序 / App 调起随机串 */
        String nonceStr,
        /** 微信小程序 / App 调起时间戳(10 位秒级) */
        String timeStamp,
        /** 微信小程序签名类型 RSA */
        String signType,
        /** 微信小程序 paySign */
        String paySign,
        /** 微信 App 调起签名 sign */
        String sign,
        /** 渠道交易号(下单阶段通常为空) */
        String channelTradeNo) {

    /** H5 跳转载荷 */
    public static ChannelCreateResult h5Redirect(String payUrl) {
        return new ChannelCreateResult("H5_REDIRECT", payUrl, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    /** 支付宝 App 支付 orderStr 载荷 */
    public static ChannelCreateResult alipayApp(String orderStr) {
        return new ChannelCreateResult("ALIPAY_APP", null, orderStr, null, null, null, null, null, null,
                null, null, null, null);
    }

    /** 微信小程序调起载荷 */
    public static ChannelCreateResult wechatMiniapp(String appId, String timeStamp, String nonceStr,
                                                     String packageValue, String signType, String paySign) {
        return new ChannelCreateResult("WECHAT_MINIAPP", null, null, appId, null, null, packageValue,
                nonceStr, timeStamp, signType, paySign, null, null);
    }

    /** 微信 App 调起载荷 */
    public static ChannelCreateResult wechatApp(String appId, String partnerId, String prepayId,
                                                String packageValue, String nonceStr, String timeStamp,
                                                String sign) {
        return new ChannelCreateResult("WECHAT_APP", null, null, appId, partnerId, prepayId, packageValue,
                nonceStr, timeStamp, null, null, sign, null);
    }
}
