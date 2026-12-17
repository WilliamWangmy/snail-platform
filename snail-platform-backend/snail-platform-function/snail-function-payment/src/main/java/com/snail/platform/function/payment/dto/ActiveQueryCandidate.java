package com.snail.platform.function.payment.dto;

/**
 * 职责:主动查单候选投影——扫描 pay_order_channel 关联 pay_order 结果的最小字段。
 *
 * @param payNo       支付单号
 * @param channelCode 渠道代码
 * @param tenantId    支付单归属租户 ID
 */
public record ActiveQueryCandidate(String payNo, String channelCode, Long tenantId) {
}
