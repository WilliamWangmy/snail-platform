package com.snail.platform.function.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 职责:渠道配置保存/修改/启停/环境切换入参。
 * 口径:密钥字段为空/null 表示保留已存密文,非空整项覆盖;不提供清除字段。
 * 按端参数缺失不拒绝保存,仅使该端 perEndReady=false。
 */
public record ChannelConfigSaveRequest(
        @NotBlank(message = "环境不能为空")
        String environment, // 环境枚举,必填

        @NotNull(message = "启用状态不能为空")
        Boolean enabled, // 启用开关,必填

        String appIdH5, // H5 应用标识,可空
        String appIdMiniapp, // 小程序应用标识,可空
        String appIdApp, // App 应用标识,可空
        String merchantId, // 商户号/商户标识,可空
        String merchantCertSerial, // 商户证书序列号,可空
        String wechatPublicKeyId, // 微信支付公钥 ID,可空
        String merchantPrivateKey, // 支付宝应用私钥/微信商户私钥,空保留
        String alipayPublicKey, // 支付宝公钥,空保留
        String wechatPublicKey, // 微信支付公钥,空保留
        String apiV3Key, // 微信 APIv3 密钥,空保留
        String miniappAppSecret) { // 小程序 appSecret,空保留
}
