package com.snail.platform.function.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 职责:移动端最小创建支付单入参——只填标题与金额,业务单号系统生成,caller=mobile,
 * 付款人/租户取当前登录上下文。
 */
public record MobileOrderCreateRequest(
        @NotBlank(message = "订单标题不能为空")
        @Size(max = 200, message = "订单标题不能超过 200 字符")
        String title, // 订单标题,必填,<=200

        @NotBlank(message = "金额不能为空")
        @Pattern(regexp = "^\\d+(\\.\\d{1,2})?$", message = "金额格式不正确，最多两位小数")
        String amount) { // 金额,人民币元字符串,必填,>0 且最多两位小数
}
