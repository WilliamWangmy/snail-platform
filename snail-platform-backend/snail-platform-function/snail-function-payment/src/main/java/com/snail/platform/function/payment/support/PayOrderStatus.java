package com.snail.platform.function.payment.support;

import com.snail.platform.framework.core.exception.BizException;

/**
 * 职责:支付单状态枚举——接口字符串 PENDING/PAID/CLOSED 与数据库 0/1/2 的唯一映射处。
 * 口径:所有出参使用枚举名,查询参数仅接受三枚举值,不接受 DB 整数。
 */
public enum PayOrderStatus {

    /** 待支付(DB 0) */
    PENDING(PaymentConstants.ORDER_STATUS_PENDING),

    /** 已支付(DB 1) */
    PAID(PaymentConstants.ORDER_STATUS_PAID),

    /** 已关闭(DB 2) */
    CLOSED(PaymentConstants.ORDER_STATUS_CLOSED);

    /** 数据库码值 */
    private final int code;

    PayOrderStatus(int code) {
        this.code = code;
    }

    /**
     * @return 数据库码值 0/1/2
     */
    public int code() {
        return code;
    }

    /**
     * DB 码值转枚举;未知码视为数据异常
     *
     * @param code 数据库码值
     * @return 状态枚举
     */
    public static PayOrderStatus fromCode(Integer code) {
        if (code != null) {
            for (PayOrderStatus status : values()) {
                if (status.code == code) {
                    return status;
                }
            }
        }
        throw new IllegalStateException("未知支付单状态码: " + code);
    }

    /**
     * 解析接口查询参数状态;非法值按 400 拒绝
     *
     * @param value 接口字符串,可为空(返回 null 表示不筛选)
     * @return 状态枚举或 null
     */
    public static PayOrderStatus parseQueryValue(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return PayOrderStatus.valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            throw BizException.badRequest("状态仅支持 PENDING/PAID/CLOSED");
        }
    }
}
