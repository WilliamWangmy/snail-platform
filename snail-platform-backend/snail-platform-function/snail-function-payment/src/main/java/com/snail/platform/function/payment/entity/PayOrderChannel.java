package com.snail.platform.function.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.snail.platform.framework.db.entity.TenantAuditedEntity;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * 职责:pay_order_channel 表 PO。同一支付单在某渠道的下单尝试,每支付单每渠道一行;
 * 租户托管,状态 0 进行中/未关闭 1 已确认支付 2 已关闭。
 */
@Getter
@Setter
@TableName("pay_order_channel")
public class PayOrderChannel extends TenantAuditedEntity {

    /** 尝试主键 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 支付单号 */
    private String payNo;

    /** 渠道代码:ALIPAY/WECHAT */
    private String channelCode;

    /** 最近发起端:H5/MINIAPP/APP */
    private String terminal;

    /** 渠道交易号 */
    private String channelTradeNo;

    /** 尝试状态:0 进行中/未关闭 1 已确认支付 2 已关闭 */
    private Integer status;

    /** 最近查单时间,主动查单节流 */
    private LocalDateTime lastQueryTime;
}
