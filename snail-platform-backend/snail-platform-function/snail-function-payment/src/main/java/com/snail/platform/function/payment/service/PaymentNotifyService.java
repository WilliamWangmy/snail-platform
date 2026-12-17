package com.snail.platform.function.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.util.SnailDateFormats;
import com.snail.platform.function.notify.api.NotifyApi;
import com.snail.platform.function.notify.api.NotifyApi.NotifySendCommand;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentOrderLock;
import com.snail.platform.function.payment.support.PaymentSupport;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 职责:支付成功站内通知——首次转已支付后提交后发送、失败待重试与每分钟补偿;
 * 发送入口统一持有支付单锁并以 notify_state CAS 抢占发送权,补偿前用 NotifyApi.existsByBiz 防重;
 * 通知失败不回滚支付状态、不影响回调应答。
 * 上游:支付状态跃迁调用点(先释放订单锁再调用)与 PaymentNotifyRetryJob;下游:NotifyApi.send / existsByBiz。
 */
@Service
public class PaymentNotifyService {

    private static final Logger log = LoggerFactory.getLogger(PaymentNotifyService.class);

    /** 通知发送人署名:系统代发 */
    private static final String SENDER_NAME = "系统通知";

    /** 最大退避分钟数 */
    private static final int MAX_BACKOFF_MINUTES = 30;

    /** 发送中占用超时分钟数:进程异常中断后补偿任务可据此回收 SENDING 状态 */
    private static final int SENDING_TIMEOUT_MINUTES = 1;

    private final PayOrderMapper orderMapper;
    private final NotifyApi notifyApi;
    private final PaymentOrderLock orderLock;
    private final SnailPaymentProperties properties;

    /** 注入通知依赖与支付配置。 */
    public PaymentNotifyService(PayOrderMapper orderMapper, NotifyApi notifyApi,
                                PaymentOrderLock orderLock, SnailPaymentProperties properties) {
        this.orderMapper = orderMapper;
        this.notifyApi = notifyApi;
        this.orderLock = orderLock;
        this.properties = properties;
    }

    /**
     * 发送/重发单笔已支付订单通知:统一先抢支付单锁,再在目标租户上下文 CAS 抢占发送权,
     * 检查 existsByBiz 后发送;任何异常只记日志不外抛。
     *
     * @param payOrderId 支付单主键
     * @param tenantId   支付单归属租户 ID,可空(为空时按订单反查)
     */
    public void sendPendingNotification(Long payOrderId, Long tenantId) {
        if (payOrderId == null) {
            return;
        }
        try {
            PayOrder probe = TenantContextHolder.withoutTenant(() -> orderMapper.selectById(payOrderId));
            if (probe == null) {
                return;
            }
            String token = orderLock.tryLock(probe.getPayNo());
            if (token == null) {
                return;
            }
            try {
                Long targetTenant = probe.getTenantId() != null ? probe.getTenantId() : tenantId;
                if (targetTenant == null) {
                    return;
                }
                TenantContextHolder.asTenant(targetTenant, () -> {
                    doSend(payOrderId);
                    return null;
                });
            } finally {
                orderLock.unlock(probe.getPayNo(), token);
            }
        } catch (Exception e) {
            log.warn("支付成功通知发送异常 payOrderId={}: {}", payOrderId, PaymentSupport.safeMessage(e));
        }
    }

    /** 租户上下文内执行 CAS 抢占、防重检查、发送与状态收尾 */
    private void doSend(Long payOrderId) {
        PayOrder order = orderMapper.selectById(payOrderId);
        if (order == null || order.getStatus() == null
                || order.getStatus() != PaymentConstants.ORDER_STATUS_PAID) {
            return;
        }
        if (order.getNotifyState() != null && order.getNotifyState() == PaymentConstants.NOTIFY_STATE_SENT) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        // CAS 抢占发送权:待发送/失败待重试,或已超时的发送中(进程异常退出后的回收窗口)
        int claimed = orderMapper.update(new PayOrder(), Wrappers.<PayOrder>lambdaUpdate()
                .set(PayOrder::getNotifyState, PaymentConstants.NOTIFY_STATE_SENDING)
                .set(PayOrder::getNotifyNextTime, now.plusMinutes(SENDING_TIMEOUT_MINUTES))
                .eq(PayOrder::getId, payOrderId)
                .eq(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PAID)
                .and(w -> w.in(PayOrder::getNotifyState, PaymentConstants.NOTIFY_STATE_PENDING,
                                PaymentConstants.NOTIFY_STATE_FAILED)
                        .or(o -> o.eq(PayOrder::getNotifyState, PaymentConstants.NOTIFY_STATE_SENDING)
                                .le(PayOrder::getNotifyNextTime, now))));
        if (claimed != 1) {
            return;
        }
        int retryCount = order.getNotifyRetryCount() == null ? 0 : order.getNotifyRetryCount();
        try {
            if (notifyApi.existsByBiz(PaymentConstants.BIZ_TYPE_PAYMENT_SUCCESS, payOrderId)) {
                updateNotifyState(order, PaymentConstants.NOTIFY_STATE_SENT, retryCount, null);
                return;
            }
            String content = buildContent(order);
            notifyApi.send(new NotifySendCommand(order.getTenantId(), PaymentConstants.NOTIFY_TITLE, content,
                    PaymentConstants.BIZ_TYPE_PAYMENT_SUCCESS, order.getId(), null, SENDER_NAME,
                    List.of(order.getUserId()), Set.of("inner"), null));
            updateNotifyState(order, PaymentConstants.NOTIFY_STATE_SENT, retryCount, null);
        } catch (Exception e) {
            int retry = retryCount + 1;
            LocalDateTime next = LocalDateTime.now().plusMinutes(backoffMinutes(retry));
            log.warn("支付成功通知发送失败 payOrderId={} retry={}: {}", payOrderId, retry,
                    PaymentSupport.safeMessage(e));
            updateNotifyState(order, PaymentConstants.NOTIFY_STATE_FAILED, retry, next);
        }
    }

    /**
     * 补偿扫描:待发送/失败待重试/超时发送中的已支付订单,逐单交由 sendPendingNotification 加锁重试。
     */
    public void retryPendingNotifications() {
        LocalDateTime now = LocalDateTime.now();
        List<PayOrder> orders = TenantContextHolder.withoutTenant(() -> orderMapper.selectList(
                Wrappers.<PayOrder>lambdaQuery()
                        .select(PayOrder::getId, PayOrder::getPayNo, PayOrder::getTenantId)
                        .eq(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PAID)
                        .in(PayOrder::getNotifyState, PaymentConstants.NOTIFY_STATE_PENDING,
                                PaymentConstants.NOTIFY_STATE_FAILED, PaymentConstants.NOTIFY_STATE_SENDING)
                        .and(w -> w.isNull(PayOrder::getNotifyNextTime)
                                .or().le(PayOrder::getNotifyNextTime, now))
                        .orderByAsc(PayOrder::getId)
                        .last("LIMIT " + properties.getNotifyRetryBatch())));
        for (PayOrder order : orders) {
            try {
                sendPendingNotification(order.getId(), order.getTenantId());
            } catch (Exception e) {
                log.warn("通知补偿处理失败 payNo={}: {}", order.getPayNo(), PaymentSupport.safeMessage(e));
            }
        }
    }

    /**
     * 更新通知状态列;条件锁归属已由调用方(发送权 CAS)保证,更新失败仅告警待补偿回收。
     *
     * @param order      支付单
     * @param state      目标通知状态
     * @param retryCount 重试次数
     * @param nextTime   下次补偿时间,可空
     */
    private void updateNotifyState(PayOrder order, int state, int retryCount, LocalDateTime nextTime) {
        try {
            orderMapper.update(new PayOrder(), Wrappers.<PayOrder>lambdaUpdate()
                    .set(PayOrder::getNotifyState, state)
                    .set(PayOrder::getNotifyRetryCount, retryCount)
                    .set(PayOrder::getNotifyNextTime, nextTime)
                    .eq(PayOrder::getId, order.getId()));
        } catch (Exception e) {
            log.warn("更新通知状态失败 payOrderId={}: {}", order.getId(), PaymentSupport.safeMessage(e));
        }
    }

    /**
     * 组装通知正文:支付单号/订单标题/金额/支付时间,无跳转链接。
     *
     * @param order 已支付订单
     * @return 正文文本
     */
    private static String buildContent(PayOrder order) {
        String paidTime = order.getPaidTime() == null ? "—" : order.getPaidTime().format(SnailDateFormats.DATETIME);
        long amountFen = order.getAmount() == null ? 0L : order.getAmount();
        String amount = BigDecimal.valueOf(amountFen, 2).toPlainString();
        return "支付单号：" + order.getPayNo()
                + "\n订单标题：" + order.getTitle()
                + "\n支付金额：" + amount + " 元"
                + "\n支付时间：" + paidTime;
    }

    /**
     * 失败退避分钟数:2/4/8/16/30 封顶。
     *
     * @param retryCount 已重试次数
     * @return 下次补偿延后分钟数
     */
    private static int backoffMinutes(int retryCount) {
        int shift = Math.min(Math.max(retryCount, 0), 5);
        return Math.min(MAX_BACKOFF_MINUTES, 1 << Math.max(shift, 1));
    }
}
