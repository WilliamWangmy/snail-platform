package com.snail.platform.function.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.snail.platform.function.payment.dto.ActiveQueryCandidate;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 职责:pay_order_channel 表数据访问;主动查单候选扫描按进行中尝试关联待支付订单,
 * 按最近查单时间/创建时间升序取批并在内存按 payNo 去重。
 */
public interface PayOrderChannelMapper extends BaseMapper<PayOrderChannel> {

    /**
     * 扫描主动查单候选:进行中尝试 + 待支付订单 + 订单创建满最小年龄 + 尝试距上次查单满间隔。
     * 调用方须在 withoutTenant 窗口内执行(跨租户调度),租户归属由返回行携带。
     *
     * @param minAgeMinutes   订单创建至少经过分钟数
     * @param intervalMinutes 同渠道尝试距上次查单至少经过分钟数
     * @param limit           最多取回行数
     * @return 候选行(可能同一 payNo 多行)
     */
    @Select("SELECT c.pay_no AS payNo, c.channel_code AS channelCode, c.tenant_id AS tenantId "
            + "FROM pay_order_channel c JOIN pay_order o ON o.pay_no = c.pay_no AND o.status = 0 AND o.deleted = 0 "
            + "WHERE c.status = 0 AND c.deleted = 0 "
            + "AND TIMESTAMPDIFF(MINUTE, o.create_time, NOW()) >= #{minAgeMinutes} "
            + "AND (c.last_query_time IS NULL OR TIMESTAMPDIFF(MINUTE, c.last_query_time, NOW()) >= #{intervalMinutes}) "
            + "ORDER BY COALESCE(c.last_query_time, o.create_time) ASC, c.id ASC LIMIT #{limit}")
    List<ActiveQueryCandidate> selectActiveQueryCandidates(@Param("minAgeMinutes") int minAgeMinutes,
                                                           @Param("intervalMinutes") int intervalMinutes,
                                                           @Param("limit") int limit);
}
