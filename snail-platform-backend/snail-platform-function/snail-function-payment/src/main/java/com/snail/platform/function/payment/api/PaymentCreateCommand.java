package com.snail.platform.function.payment.api;

/**
 * 职责:PaymentApi 创建支付单命令。
 *
 * @param caller      调用方标识(非空,<=64)
 * @param bizNo       调用方业务单号(非空,<=64)
 * @param title       订单标题(非空,<=200)
 * @param amountFen   金额,单位分,>0
 * @param payerUserId 付款用户 ID(非空,须在目标租户内启用)
 * @param tenantId    目标租户 ID(非空,须可用)
 */
public record PaymentCreateCommand(
        String caller,
        String bizNo,
        String title,
        long amountFen,
        Long payerUserId,
        Long tenantId) {
}
