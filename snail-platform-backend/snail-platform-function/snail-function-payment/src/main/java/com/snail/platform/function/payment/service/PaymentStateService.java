package com.snail.platform.function.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.payment.entity.PayChannelRecord;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayChannelRecordMapper;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:支付状态与渠道结果应用单点——支付单 CAS 跃迁、渠道尝试维护、渠道记录只增写入。
 * 口径:状态更新只通过带当前状态条件的 UPDATE(影响行数判首次跃迁);已支付终态不回退;
 * 回调成功记录先插入以 (channel_code, notify_id) 唯一键做并发去重,冲突时整事务回滚由调用方幂等返回。
 * 上游:回调/查单/同步/关闭/移动端服务;下游:pay_order / pay_order_channel / pay_channel_record。
 */
@Service
public class PaymentStateService {

    private final PayOrderMapper orderMapper;
    private final PayOrderChannelMapper channelMapper;
    private final PayChannelRecordMapper recordMapper;

    /** 注入支付单、渠道尝试与渠道记录数据访问。 */
    public PaymentStateService(PayOrderMapper orderMapper, PayOrderChannelMapper channelMapper,
                               PayChannelRecordMapper recordMapper) {
        this.orderMapper = orderMapper;
        this.channelMapper = channelMapper;
        this.recordMapper = recordMapper;
    }

    /**
     * 应用渠道确认已支付(回调/查单/同步/关闭共用事务):
     * 写渠道记录 SUCCESS → 更新渠道尝试已支付 → CAS 支付单 PENDING/CLOSED → PAID 并标记通知待发。
     * 回调传入 notifyId 时先插入成功记录,唯一键冲突抛 DuplicateKeyException 回滚并由调用方按幂等成功处理。
     *
     * @param order             当前租户上下文内的支付单
     * @param channelCode       渠道代码
     * @param channelTradeNo    渠道交易号
     * @param paidTime          渠道支付时间,空取当前时间
     * @param recordType        记录类型 NOTIFY/QUERY/CLOSE/SYNC
     * @param rawStatus         渠道原始状态
     * @param notifyId          回调成功记录写入的通知 ID;非回调为 null
     * @param externalNotifyId  原始渠道通知 ID 快照,可空
     * @return true 表示本次发生首次跃迁(需触发一次通知),false 表示订单已是已支付
     */
    @Transactional
    public boolean applyPaid(PayOrder order, String channelCode, String channelTradeNo,
                             LocalDateTime paidTime, String recordType, String rawStatus,
                             String notifyId, String externalNotifyId) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime actualPaidTime = paidTime == null ? now : paidTime;
        PayChannelRecord record = newRecord(order, channelCode, recordType, PaymentConstants.RESULT_SUCCESS,
                externalNotifyId, channelTradeNo, rawStatus, null);
        record.setNotifyId(notifyId);
        // 成功回调记录先插:唯一键 (channel_code, notify_id) 作为并发重复回调的收敛闸
        recordMapper.insert(record);
        updateAttemptPaid(order.getPayNo(), channelCode, channelTradeNo, now);
        int affected = orderMapper.update(new PayOrder(), Wrappers.<PayOrder>lambdaUpdate()
                .set(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PAID)
                .set(PayOrder::getChannelCode, channelCode)
                .set(PayOrder::getChannelTradeNo, channelTradeNo)
                .set(PayOrder::getPaidTime, actualPaidTime)
                .set(PayOrder::getNotifyState, PaymentConstants.NOTIFY_STATE_PENDING)
                .set(PayOrder::getNotifyRetryCount, 0)
                .set(PayOrder::getNotifyNextTime, null)
                .eq(PayOrder::getPayNo, order.getPayNo())
                .in(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PENDING,
                        PaymentConstants.ORDER_STATUS_CLOSED));
        return affected == 1;
    }

    /**
     * 应用查单/同步/关闭流程的非已支付结果(同事务写记录与尝试节流时间)。
     *
     * @param order        当前租户上下文内支付单
     * @param attempt      渠道尝试
     * @param result       统一查单结果(FAILED 时也落记录)
     * @param recordType   记录类型
     * @param processResult 处理结果
     * @return true 表示本次查单确认已支付并首次跃迁
     */
    @Transactional
    public boolean applyQueryResult(PayOrder order, PayOrderChannel attempt, ChannelResult result,
                                    String recordType, String processResult) {
        LocalDateTime now = LocalDateTime.now();
        boolean paid = result != null && result.state() == ChannelResult.State.PAID;
        String rawStatus = result == null ? null : result.rawStatus();
        String tradeNo = result == null ? null : result.channelTradeNo();
        String error = result == null ? null : result.errorMessage();
        PayChannelRecord record = newRecord(order, attempt.getChannelCode(), recordType, processResult,
                null, tradeNo, rawStatus, error);
        recordMapper.insert(record);
        boolean transitioned = false;
        if (paid) {
            updateAttemptPaid(order.getPayNo(), attempt.getChannelCode(), tradeNo, now);
            int affected = orderMapper.update(new PayOrder(), Wrappers.<PayOrder>lambdaUpdate()
                    .set(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PAID)
                    .set(PayOrder::getChannelCode, attempt.getChannelCode())
                    .set(PayOrder::getChannelTradeNo, tradeNo)
                    .set(PayOrder::getPaidTime, result.paidTime() == null ? now : result.paidTime())
                    .set(PayOrder::getNotifyState, PaymentConstants.NOTIFY_STATE_PENDING)
                    .set(PayOrder::getNotifyRetryCount, 0)
                    .set(PayOrder::getNotifyNextTime, null)
                    .eq(PayOrder::getPayNo, order.getPayNo())
                    .in(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PENDING,
                            PaymentConstants.ORDER_STATUS_CLOSED));
            transitioned = affected == 1;
        } else {
            channelMapper.update(new PayOrderChannel(), Wrappers.<PayOrderChannel>lambdaUpdate()
                    .set(PayOrderChannel::getLastQueryTime, now)
                    .eq(PayOrderChannel::getPayNo, order.getPayNo())
                    .eq(PayOrderChannel::getChannelCode, attempt.getChannelCode()));
        }
        return transitioned;
    }

    /**
     * 写一条非支付结果记录(可选顺带更新渠道尝试状态/查单时间),用于关闭流程与失败留痕。
     *
     * @param order             支付单,可空(入口防护失败尚未定位订单)
     * @param payNo             支付单号,order 为空时使用
     * @param channelCode       渠道代码
     * @param recordType        记录类型
     * @param processResult     处理结果
     * @param externalNotifyId  原始渠道通知 ID,可空
     * @param channelTradeNo    渠道交易号,可空
     * @param channelStatus     渠道原始状态,可空
     * @param errorMessage      错误摘要,可空
     * @param attemptStatus     渠道尝试新状态,为空不更新
     * @param attemptQueryTime  渠道尝试最近查单时间,为空不更新
     * @param tenantId          租户快照,可空
     */
    @Transactional
    public void recordResult(PayOrder order, String payNo, String channelCode, String recordType,
                             String processResult, String externalNotifyId, String channelTradeNo,
                             String channelStatus, String errorMessage, Integer attemptStatus,
                             LocalDateTime attemptQueryTime, Long tenantId) {
        LocalDateTime now = LocalDateTime.now();
        PayChannelRecord record = new PayChannelRecord();
        record.setPayNo(order != null ? order.getPayNo() : payNo);
        record.setChannelCode(channelCode);
        record.setRecordType(recordType);
        record.setNotifyId(null);
        record.setExternalNotifyId(externalNotifyId);
        record.setChannelTradeNo(channelTradeNo);
        record.setChannelStatus(channelStatus);
        record.setProcessResult(processResult);
        record.setErrorMessage(truncate(errorMessage, 500));
        record.setTenantId(order != null ? order.getTenantId() : tenantId);
        record.setCreateTime(now);
        recordMapper.insert(record);
        String targetPayNo = order != null ? order.getPayNo() : payNo;
        if (targetPayNo != null && (attemptStatus != null || attemptQueryTime != null)) {
            var wrapper = Wrappers.<PayOrderChannel>lambdaUpdate()
                    .eq(PayOrderChannel::getPayNo, targetPayNo)
                    .eq(PayOrderChannel::getChannelCode, channelCode);
            if (attemptStatus != null) {
                wrapper.set(PayOrderChannel::getStatus, attemptStatus);
            }
            if (attemptQueryTime != null) {
                wrapper.set(PayOrderChannel::getLastQueryTime, attemptQueryTime);
            }
            if (channelTradeNo != null && !channelTradeNo.isBlank()) {
                wrapper.set(PayOrderChannel::getChannelTradeNo, channelTradeNo);
            }
            channelMapper.update(new PayOrderChannel(), wrapper);
        }
    }

    /**
     * 支付单 PENDING → CLOSED 条件更新(仅待支付行生效)。
     *
     * @param order 当前租户上下文内支付单
     * @return 影响行数 1 成功,0 状态已被并发改变
     */
    @Transactional
    public int casClose(PayOrder order) {
        return orderMapper.update(new PayOrder(), Wrappers.<PayOrder>lambdaUpdate()
                .set(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_CLOSED)
                .eq(PayOrder::getPayNo, order.getPayNo())
                .eq(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PENDING));
    }

    /** 更新渠道尝试为已确认支付 */
    private void updateAttemptPaid(String payNo, String channelCode, String channelTradeNo, LocalDateTime now) {
        channelMapper.update(new PayOrderChannel(), Wrappers.<PayOrderChannel>lambdaUpdate()
                .set(PayOrderChannel::getStatus, PaymentConstants.ATTEMPT_STATUS_PAID)
                .set(PayOrderChannel::getChannelTradeNo, channelTradeNo)
                .set(PayOrderChannel::getLastQueryTime, now)
                .eq(PayOrderChannel::getPayNo, payNo)
                .eq(PayOrderChannel::getChannelCode, channelCode));
    }

    /** 构造只增渠道记录行 */
    private static PayChannelRecord newRecord(PayOrder order, String channelCode, String recordType,
                                              String processResult, String externalNotifyId,
                                              String channelTradeNo, String channelStatus, String error) {
        PayChannelRecord record = new PayChannelRecord();
        record.setPayNo(order.getPayNo());
        record.setChannelCode(channelCode);
        record.setRecordType(recordType);
        record.setNotifyId(null);
        record.setExternalNotifyId(externalNotifyId);
        record.setChannelTradeNo(channelTradeNo);
        record.setChannelStatus(channelStatus);
        record.setProcessResult(processResult);
        record.setErrorMessage(truncate(error, 500));
        record.setTenantId(order.getTenantId());
        record.setCreateTime(LocalDateTime.now());
        return record;
    }

    /** 按列宽截断错误摘要,超长保留前缀。 */
    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max);
    }
}
