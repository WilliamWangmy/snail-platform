package com.snail.platform.function.external.api;

import java.time.LocalDateTime;

/**
 * 职责:渠道查单统一结果——state 为厂商无关状态,由支付状态服务决定是否跃迁订单。
 */
public record ChannelResult(
        /** 统一状态:PAID 已支付 / PENDING 待支付 / CLOSED 已关闭 / NOT_EXIST 渠道无单 / FAILED 失败 */
        State state,
        /** 渠道交易号 */
        String channelTradeNo,
        /** 渠道支付时间 */
        LocalDateTime paidTime,
        /** 渠道原始状态(支付宝 trade_status / 微信 trade_state) */
        String rawStatus,
        /** 错误摘要(可为空) */
        String errorMessage) {

    /** 统一渠道状态枚举 */
    public enum State {
        PAID,
        PENDING,
        CLOSED,
        NOT_EXIST,
        FAILED
    }

    /** 构造无交易号的查询结果 */
    public static ChannelResult of(State state, String rawStatus, String errorMessage) {
        return new ChannelResult(state, null, null, rawStatus, errorMessage);
    }
}
