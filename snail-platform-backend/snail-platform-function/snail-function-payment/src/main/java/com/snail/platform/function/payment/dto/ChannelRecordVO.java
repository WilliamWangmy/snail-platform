package com.snail.platform.function.payment.dto;

import java.time.LocalDateTime;

/**
 * 职责:支付单详情页最近渠道记录摘要——只展示类型/渠道/状态/处理结果/时间,不含密钥与回调原文。
 */
public record ChannelRecordVO(
        String channelCode, // 渠道代码
        String recordType, // 记录类型
        String channelTradeNo, // 渠道交易号,可空
        String channelStatus, // 渠道原始状态,可空
        String processResult, // 处理结果码
        String errorMessage, // 错误摘要,可空
        LocalDateTime createTime) { // 记录时间
}
