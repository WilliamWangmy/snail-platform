package com.snail.platform.function.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.snail.platform.framework.db.entity.TenantAuditedEntity;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * 职责:pay_order 表 PO。平台统一商户支付订单,租户托管(tenant_id + 审计四列由框架维护)。
 * 状态约定:0 待支付 / 1 已支付 / 2 已关闭;通知状态 0 无需 1 待发 2 已发 3 失败待重试。
 */
@Getter
@Setter
@TableName("pay_order")
public class PayOrder extends TenantAuditedEntity {

    /** 支付单主键 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 全局唯一支付单号,同时作为渠道 out_trade_no */
    private String payNo;

    /** 调用方标识 */
    private String caller;

    /** 调用方业务单号 */
    private String bizNo;

    /** 付款用户 ID */
    private Long userId;

    /** 订单标题 */
    private String title;

    /** 金额,单位分 */
    private Long amount;

    /** 币种,固定 CNY */
    private String currency;

    /** 状态:0 待支付 1 已支付 2 已关闭 */
    private Integer status;

    /** 成功渠道 */
    private String channelCode;

    /** 渠道交易号 */
    private String channelTradeNo;

    /** 支付时间 */
    private LocalDateTime paidTime;

    /** 过期时间 */
    private LocalDateTime expireTime;

    /** 通知状态:0 无需 1 待发 2 已发 3 失败待重试 */
    private Integer notifyState;

    /** 通知重试次数 */
    private Integer notifyRetryCount;

    /** 下次通知补偿时间 */
    private LocalDateTime notifyNextTime;
}
