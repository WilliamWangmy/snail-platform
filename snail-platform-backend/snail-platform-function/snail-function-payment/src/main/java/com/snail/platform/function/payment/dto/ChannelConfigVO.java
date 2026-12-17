package com.snail.platform.function.payment.dto;

import java.util.Map;

/**
 * 职责:渠道配置脱敏出参——只返回非密字段、密钥 configured 布尔、按端可用矩阵与只读 notifyUrl,
 * 任何密钥明文/密文都不返回。
 *
 * @param channelCode     渠道代码
 * @param channelName     渠道名称
 * @param environment     环境
 * @param enabled         是否启用
 * @param appIdH5         H5 应用标识
 * @param appIdMiniapp    小程序应用标识
 * @param appIdApp        App 应用标识
 * @param merchantId      商户号/商户标识
 * @param merchantCertSerial 商户证书序列号
 * @param wechatPublicKeyId 微信支付公钥 ID
 * @param secretConfigured 各密钥是否已配置(true/false)
 * @param perEndReady     按端参数完整可用矩阵 {H5,MINIAPP,APP}
 * @param notifyUrl       只读回调地址(全局基址拼接)
 * @param configVersion   配置版本
 */
public record ChannelConfigVO(
        String channelCode, // 渠道代码
        String channelName, // 渠道名称
        String environment, // 渠道环境
        boolean enabled, // 是否启用
        String appIdH5, // H5 应用标识,可空
        String appIdMiniapp, // 小程序应用标识,可空
        String appIdApp, // App 应用标识,可空
        String merchantId, // 商户号/商户标识,可空
        String merchantCertSerial, // 商户证书序列号,可空
        String wechatPublicKeyId, // 微信支付公钥 ID,可空
        Map<String, Boolean> secretConfigured, // 各密钥是否已配置(true/false)
        Map<String, Boolean> perEndReady, // 按端参数完整可用矩阵 {H5,MINIAPP,APP}
        String notifyUrl, // 只读回调地址
        int configVersion) { // 配置版本
}
