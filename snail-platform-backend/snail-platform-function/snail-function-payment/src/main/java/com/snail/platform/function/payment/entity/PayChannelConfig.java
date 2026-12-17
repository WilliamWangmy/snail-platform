package com.snail.platform.function.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 职责:pay_channel_config 表 PO。平台级单生效配置(ignore 表),每渠道(ALIPAY/WECHAT)一行,
 * V7 预置两行默认禁用;密钥类字段仅存 enc:v1 密文,接口不返回明文/密文。
 */
@Getter
@Setter
@TableName("pay_channel_config")
public class PayChannelConfig {

    /** 配置主键 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 渠道代码:ALIPAY/WECHAT */
    private String channelCode;

    /** 环境:支付宝 SANDBOX/PROD,微信 PROD/TEST */
    private String environment;

    /** 启用开关:0 禁用 1 启用 */
    private Integer enabled;

    /** H5 应用标识 */
    private String appIdH5;

    /** 小程序应用标识 */
    private String appIdMiniapp;

    /** App 应用标识 */
    private String appIdApp;

    /** 商户号/商户标识 */
    private String merchantId;

    /** 微信支付公钥 ID(PUB_KEY_ID_ 前缀) */
    private String platformPublicKeyId;

    /** 商户 API 证书序列号 */
    private String merchantCertSerial;

    /** 商户私钥密文 */
    private String merchantPrivateKeyCiphertext;

    /** 平台公钥密文(支付宝公钥 / 微信支付公钥) */
    private String platformPublicKeyCiphertext;

    /** 微信 APIv3 密钥密文 */
    private String apiV3KeyCiphertext;

    /** 小程序 appSecret 密文 */
    private String miniappAppSecretCiphertext;

    /** 配置版本,每次变更递增 */
    private Integer configVersion;
}
