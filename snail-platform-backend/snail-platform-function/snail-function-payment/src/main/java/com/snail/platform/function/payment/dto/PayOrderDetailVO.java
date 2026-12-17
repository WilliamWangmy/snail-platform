package com.snail.platform.function.payment.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 职责:管理端支付订单详情出参——列表字段 + 渠道交易号/支付时间/最近渠道记录摘要。
 */
public record PayOrderDetailVO(
        String payNo, // 支付单号
        String bizNo, // 业务单号
        String caller, // 调用方标识
        String title, // 订单标题
        long amountFen, // 金额,单位分
        String amount, // 金额,两位小数元字符串
        String currency, // 币种
        String status, // 状态字符串枚举
        String channelCode, // 成功渠道代码,可空
        String channelTradeNo, // 渠道交易号,可空
        LocalDateTime paidTime, // 支付时间,可空
        LocalDateTime expireTime, // 过期时间
        LocalDateTime createTime, // 创建时间
        Long userId, // 付款用户ID
        String username, // 付款人登录名,可空
        String userNickname, // 付款人昵称,可空
        Long tenantId, // 归属租户ID
        String tenantName, // 租户名称,可空
        List<ChannelRecordVO> records) { // 最近渠道记录摘要
}
