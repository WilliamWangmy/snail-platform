package com.snail.platform.function.external.api;

import java.time.LocalDateTime;

/**
 * 职责:渠道下单统一入参——payment 在解密凭据后按次传入,客户端不读配置表、不落交易密钥。
 *
 * @param channelCode  渠道代码:ALIPAY/WECHAT
 * @param environment  渠道环境:支付宝 SANDBOX/PROD,微信 PROD/TEST
 * @param terminal     端形态:H5/MINIAPP/APP
 * @param payNo        支付单号,同时作为渠道 out_trade_no
 * @param title        订单标题(客户端做渠道敏感字符清理)
 * @param amountFen    金额,单位分,>0
 * @param expireTime   支付单过期时间
 * @param clientIp     客户端 IP,微信 H5/APP 下单场景信息必填
 * @param credential   渠道凭据(含明文密钥,仅本次调用内存使用)
 * @param payerOpenid  微信小程序付款人 openid,MINIAPP 下单必填
 * @param h5ReturnUrl  H5 结果/回跳页面完整地址(已带 payNo),H5 下单必填
 * @param notifyUrl    渠道异步通知完整地址
 */
public record ChannelCreateRequest(
        String channelCode,
        String environment,
        String terminal,
        String payNo,
        String title,
        long amountFen,
        LocalDateTime expireTime,
        String clientIp,
        ChannelCredential credential,
        String payerOpenid,
        String h5ReturnUrl,
        String notifyUrl) {
}
