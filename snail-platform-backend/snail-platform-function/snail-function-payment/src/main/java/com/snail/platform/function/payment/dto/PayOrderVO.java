package com.snail.platform.function.payment.dto;

import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.support.PayOrderStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 职责:支付单基础出参——用于通用创建、移动端创建/列表/同步结果。
 * 口径:status 为字符串枚举 PENDING/PAID/CLOSED;金额同时给 amountFen(分) 与 amount(两位小数元)。
 */
public record PayOrderVO(
        String payNo, // 支付单号
        String bizNo, // 业务单号
        String caller, // 调用方标识
        String title, // 订单标题
        long amountFen, // 金额,单位分
        String amount, // 金额,两位小数元字符串
        String currency, // 币种,固定CNY
        String status, // 状态字符串:PENDING/PAID/CLOSED
        String channelCode, // 成功渠道代码,可空
        String channelTradeNo, // 渠道交易号,可空
        LocalDateTime paidTime, // 支付时间,可空
        LocalDateTime expireTime, // 过期时间
        LocalDateTime createTime, // 创建时间
        Long userId, // 付款用户ID
        Long tenantId) { // 归属租户ID

    /** 实体转 VO */
    public static PayOrderVO of(PayOrder order) {
        long amountFen = order.getAmount() == null ? 0L : order.getAmount();
        return new PayOrderVO(order.getPayNo(), order.getBizNo(), order.getCaller(), order.getTitle(),
                amountFen, yuanOf(amountFen), order.getCurrency(),
                PayOrderStatus.fromCode(order.getStatus()).name(), order.getChannelCode(),
                order.getChannelTradeNo(), order.getPaidTime(), order.getExpireTime(),
                order.getCreateTime(), order.getUserId(), order.getTenantId());
    }

    /** 分转两位小数元字符串 */
    public static String yuanOf(long amountFen) {
        return BigDecimal.valueOf(amountFen, 2).toPlainString();
    }
}
