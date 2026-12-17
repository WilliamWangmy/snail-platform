package com.snail.platform.function.payment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 职责:HTTP 通用创建支付单入参——平台受控入口,权限码 platform:payment:order:create。
 * 口径:amount 为人民币元字符串(最多两位小数且 >0),后端精确转分存储。
 */
public record PayOrderCreateRequest(
        @NotBlank(message = "调用方标识不能为空")
        @Size(max = 64, message = "调用方标识不能超过 64 字符")
        String caller, // 调用方标识,必填,<=64

        @NotBlank(message = "业务单号不能为空")
        @Size(max = 64, message = "业务单号不能超过 64 字符")
        String bizNo, // 业务单号,必填,<=64

        @NotBlank(message = "订单标题不能为空")
        @Size(max = 200, message = "订单标题不能超过 200 字符")
        String title, // 订单标题,必填,<=200

        @NotBlank(message = "金额不能为空")
        @Pattern(regexp = "^\\d+(\\.\\d{1,2})?$", message = "金额格式不正确，最多两位小数")
        String amount, // 金额,人民币元字符串,必填,>0 且最多两位小数

        @NotNull(message = "付款人不能为空")
        Long payerUserId, // 付款用户 ID,必填,须属于目标租户且启用

        @NotNull(message = "目标租户不能为空")
        Long tenantId) { // 目标租户 ID,必填,须存在且可用
}
