package com.snail.platform.function.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 职责:pay_order_idem 表 PO。平台级 ignore 表,显式写 tenant_id,以 (tenant_id, caller, biz_no)
 * 复合主键映射该租户下最新支付单,支持待支付/已支付幂等与已关闭重建。
 */
@Getter
@Setter
@TableName("pay_order_idem")
public class PayOrderIdem {

    /** 归属租户 ID(复合主键一部分,显式写入) */
    @TableId(value = "tenant_id", type = IdType.INPUT)
    private Long tenantId;

    /** 调用方标识(复合主键一部分) */
    private String caller;

    /** 业务单号(复合主键一部分) */
    private String bizNo;

    /** 指向的最新支付单号 */
    private String payNo;
}
