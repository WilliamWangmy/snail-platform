package com.snail.platform.function.external.api;

import java.util.Map;

/**
 * 职责:渠道异步通知解析统一入参——保留原始请求数据供验签解密,客户端不得重序列化原 body。
 * 口径:支付宝用 formParams(已 URL 解码的表单参数),微信用 rawBody + 请求头(键统一小写)。
 */
public record ChannelNotifyRequest(
        /** 渠道代码:ALIPAY/WECHAT */
        String channelCode,
        /** 支付宝表单参数(签名字段保留,验签时剔除 sign/sign_type) */
        Map<String, String> formParams,
        /** 微信原始请求体原文(不重序列化) */
        String rawBody,
        /** 微信请求头(键统一小写,如 wechatpay-signature) */
        Map<String, String> headers,
        /** 当前渠道凭据(含支付宝公钥/微信支付公钥与 APIv3 密钥) */
        ChannelCredential credential) {

    /** 支付宝通知请求 */
    public static ChannelNotifyRequest alipay(Map<String, String> formParams, ChannelCredential credential) {
        return new ChannelNotifyRequest("ALIPAY", formParams, null, Map.of(), credential);
    }

    /** 微信通知请求 */
    public static ChannelNotifyRequest wechat(String rawBody, Map<String, String> headers,
                                              ChannelCredential credential) {
        return new ChannelNotifyRequest("WECHAT", Map.of(), rawBody, headers, credential);
    }
}
