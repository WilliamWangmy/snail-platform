package com.snail.platform.function.external.api;

/**
 * 职责:渠道查单统一入参。
 *
 * @param channelCode 渠道代码:ALIPAY/WECHAT
 * @param environment 渠道环境:支付宝 SANDBOX/PROD,微信 PROD/TEST
 * @param payNo       支付单号(渠道 out_trade_no)
 * @param terminal    发起端:H5/MINIAPP/APP(支付宝按端选择 appId 查询原交易)
 * @param credential  渠道凭据
 */
public record ChannelQueryRequest(String channelCode, String environment, String payNo, String terminal,
                                  ChannelCredential credential) {
}
