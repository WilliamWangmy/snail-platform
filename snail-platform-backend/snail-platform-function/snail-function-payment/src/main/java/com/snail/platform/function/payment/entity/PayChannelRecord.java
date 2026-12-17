package com.snail.platform.function.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * 职责:pay_channel_record 表 PO。渠道处理摘要只增不删(ignore 表);
 * 仅 process_result='SUCCESS' 的成功回调记录写 notify_id 占唯一键,失败记录 notify_id=NULL、
 * 原始通知 ID 写 external_notify_id 供审计与重试排查。
 */
@Getter
@Setter
@TableName("pay_channel_record")
public class PayChannelRecord {

    /** 记录主键 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 支付单号;回调入口防护失败尚未解析时可为空 */
    private String payNo;

    /** 渠道代码 */
    private String channelCode;

    /** 记录类型:NOTIFY/QUERY/CLOSE/SYNC/CREATE */
    private String recordType;

    /** 渠道通知 ID;仅成功回调记录写入并占唯一键 */
    private String notifyId;

    /** 原始渠道通知 ID 快照(非唯一) */
    private String externalNotifyId;

    /** 渠道交易号 */
    private String channelTradeNo;

    /** 渠道原始状态/交易状态 */
    private String channelStatus;

    /** 处理结果:SUCCESS/SIGN_FAILED/NOTIFY_ID_MISSING/RATE_LIMITED/TIMEOUT/FAILED/IGNORED 等 */
    private String processResult;

    /** 失败/异常摘要,不含密钥与回调原文 */
    private String errorMessage;

    /** 租户快照 */
    private Long tenantId;

    /** 记录时间 */
    private LocalDateTime createTime;
}
