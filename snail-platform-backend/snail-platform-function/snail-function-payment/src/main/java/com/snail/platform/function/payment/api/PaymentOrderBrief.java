package com.snail.platform.function.payment.api;

/**
 * 职责:PaymentApi 返回的支付单简要信息,供业务模块关联业务单号与支付状态。
 *
 * @param payNo     支付单号
 * @param bizNo     业务单号
 * @param status    状态字符串:PENDING/PAID/CLOSED
 * @param amountFen 金额,单位分
 * @param amount    金额,两位小数元字符串
 * @param currency  币种,固定 CNY
 */
public record PaymentOrderBrief(
        String payNo,
        String bizNo,
        String status,
        long amountFen,
        String amount,
        String currency) {
}
