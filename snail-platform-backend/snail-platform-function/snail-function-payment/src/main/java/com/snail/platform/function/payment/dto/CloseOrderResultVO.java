package com.snail.platform.function.payment.dto;

import java.util.List;

/**
 * 职责:管理端关闭订单出参——最终状态只允许 PAID(渠道确认已支付)或 CLOSED(已关闭),
 * 并附各渠道尝试结果摘要便于反馈。
 */
public record CloseOrderResultVO(
        String status, // 最终状态字符串:PAID 或 CLOSED
        List<String> channelResults) { // 各渠道尝试结果摘要列表,无渠道尝试时为空列表
}
