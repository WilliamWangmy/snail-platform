package com.snail.platform.function.external.api;

import java.time.LocalDateTime;

/**
 * 职责:渠道异步通知验签解密后的统一数据——供支付回调服务做订单/金额/appid 校验与状态跃迁。
 * 口径:notifyId 为渠道通知唯一标识(支付宝 notify_id / 微信外层通知 id),必须非空;
 * externalNotifyId 保留原始渠道通知 ID 供失败/成功记录审计。
 */
public record ChannelNotification(
        /** 渠道代码:ALIPAY/WECHAT */
        String channelCode,
        /** 支付单号(渠道 out_trade_no) */
        String payNo,
        /** 渠道交易号 */
        String channelTradeNo,
        /** 支付金额,单位分 */
        Long amountFen,
        /** 币种,如 CNY */
        String currency,
        /** 渠道支付时间 */
        LocalDateTime paidTime,
        /** 是否成功交易结果(非成功状态不置已支付) */
        boolean success,
        /** 渠道原始交易状态 */
        String rawStatus,
        /** 渠道通知唯一 ID(必填非空),成功处理记录写入 pay_channel_record.notify_id */
        String notifyId,
        /** 原始渠道通知 ID 快照 */
        String externalNotifyId,
        /** 渠道应用标识(支付宝 app_id / 微信 appid) */
        String appId,
        /** 渠道商户标识(支付宝 seller_id / 微信 mchid) */
        String sellerId) {
}
