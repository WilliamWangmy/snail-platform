package com.snail.platform.function.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.snail.platform.function.payment.entity.PayChannelRecord;

/**
 * 职责:pay_channel_record 表数据访问(只增摘要;成功回调 notify_id 唯一键由数据库兜底)。
 */
public interface PayChannelRecordMapper extends BaseMapper<PayChannelRecord> {
}
