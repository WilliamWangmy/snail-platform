package com.snail.platform.function.external.api;

/**
 * 职责:支付渠道凭据不可变载体——payment 模块解密渠道配置后在调用边界按次传入,external 客户端只读使用。
 * 安全口径:敏感字段只驻内存、不进请求快照/日志;toString 整体遮蔽密钥,防止异常或调试输出泄露。
 */
public record ChannelCredential(
        /** 渠道代码:ALIPAY/WECHAT */
        String channelCode,
        /** 渠道环境:支付宝 SANDBOX/PROD,微信 PROD/TEST */
        String environment,
        /** H5 端应用标识 */
        String appIdH5,
        /** 微信小程序应用标识 */
        String appIdMiniapp,
        /** App 端应用标识 */
        String appIdApp,
        /** 商户号/商户标识 */
        String merchantId,
        /** 微信商户 API 证书序列号 */
        String merchantCertSerial,
        /** 微信支付公钥 ID(PUB_KEY_ID_ 前缀) */
        String wechatPublicKeyId,
        /** 商户私钥明文(支付宝应用私钥 / 微信商户 API 私钥),调用边界解密后传入 */
        String merchantPrivateKey,
        /** 平台公钥明文(支付宝公钥 / 微信支付公钥) */
        String platformPublicKey,
        /** 微信 APIv3 密钥明文(32 字节) */
        String apiV3Key,
        /** 微信小程序 appSecret 明文 */
        String miniappAppSecret) {

    /** 敏感字段整体遮蔽,避免 record 默认 toString 把密钥打进日志或异常信息 */
    @Override
    public String toString() {
        return "ChannelCredential[channelCode=" + channelCode + ", environment=" + environment
                + ", secretFields=******]";
    }
}
