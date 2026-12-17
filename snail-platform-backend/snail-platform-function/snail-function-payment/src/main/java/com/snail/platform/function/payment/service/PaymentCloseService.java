package com.snail.platform.function.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.ChannelCloseRequest;
import com.snail.platform.function.external.api.ChannelCloseResult;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ChannelQueryRequest;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.payment.dto.CloseOrderResultVO;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentOrderLock;
import com.snail.platform.function.payment.support.PaymentSupport;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 职责:支付单关闭编排(管理端关闭与 30 分钟超时关闭共用):
 * 逐渠道尝试查单 → 任一已支付则应用并通知一次;全部未支付则逐渠道关单 → 全部确认后 CAS 关闭;
 * 任一渠道调用失败保持待支付等待下轮重试。逐单 Redis 锁防并发办理,通知在释放订单锁后统一发送。
 * 上游:PaymentOrderService(管理端)与 PaymentTimeoutCloseJob;下游:渠道端口 + PaymentStateService + PaymentNotifyService。
 */
@Service
public class PaymentCloseService {

    private static final Logger log = LoggerFactory.getLogger(PaymentCloseService.class);

    /** 订单读取 */
    private final PayOrderMapper orderMapper;

    /** 渠道尝试读取 */
    private final PayOrderChannelMapper channelMapper;

    /** 渠道配置与凭据解密 */
    private final PaymentChannelConfigService configService;

    /** 渠道端口路由 */
    private final PaymentChannelClientFacade channelClient;

    /** 状态/记录事务应用 */
    private final PaymentStateService stateService;

    /** 支付成功通知(锁外发送) */
    private final PaymentNotifyService notifyService;

    /** 逐单 Redis 互斥锁 */
    private final PaymentOrderLock orderLock;

    /** 注入关闭编排依赖。 */
    public PaymentCloseService(PayOrderMapper orderMapper, PayOrderChannelMapper channelMapper,
                               PaymentChannelConfigService configService, PaymentChannelClientFacade channelClient,
                               PaymentStateService stateService, PaymentNotifyService notifyService,
                               PaymentOrderLock orderLock) {
        this.orderMapper = orderMapper;
        this.channelMapper = channelMapper;
        this.configService = configService;
        this.channelClient = channelClient;
        this.stateService = stateService;
        this.notifyService = notifyService;
        this.orderLock = orderLock;
    }

    /**
     * 管理端关闭订单:仅待支付可关闭;渠道确认已支付返回 PAID,全部确认未支付返回 CLOSED;
     * 渠道调用失败保持待支付并以 502 业务拒绝,并发状态变化以 409 拒绝。
     *
     * @param payNo 支付单号
     * @return 最终状态与渠道结果摘要
     */
    public CloseOrderResultVO closeByAdmin(String payNo) {
        PayOrder probe = findWithoutTenant(payNo);
        if (probe == null) {
            throw new BizException(404, "订单不存在");
        }
        String token = orderLock.tryLock(payNo);
        if (token == null) {
            throw new BizException(409, "订单正在处理中，请稍后重试");
        }
        CloseOutcome outcome;
        try {
            outcome = TenantContextHolder.asTenant(probe.getTenantId(), () -> doClose(payNo, true));
        } finally {
            orderLock.unlock(payNo, token);
        }
        sendNotifyIfNeeded(outcome);
        return outcome == null ? null : outcome.result();
    }

    /**
     * 超时关闭单笔订单:非待支付或渠道调用失败静默保持待支付,只记日志;
     * 内部按 payNo 定位归属租户并加锁,通知在释放订单锁后统一发送。
     *
     * @param payNo 支付单号
     */
    public void closeByTimeout(String payNo) {
        PayOrder probe = findWithoutTenant(payNo);
        if (probe == null) {
            return;
        }
        String token = orderLock.tryLock(payNo);
        if (token == null) {
            return;
        }
        CloseOutcome outcome = null;
        try {
            outcome = TenantContextHolder.asTenant(probe.getTenantId(), () -> doClose(payNo, false));
        } catch (Exception e) {
            log.warn("超时关闭订单失败 payNo={}: {}", payNo, PaymentSupport.safeMessage(e));
        } finally {
            orderLock.unlock(payNo, token);
        }
        sendNotifyIfNeeded(outcome);
    }

    /** 释放订单锁后发送待发通知:通知服务内部会再次加锁并 CAS 抢占,失败不影响关闭结果 */
    private void sendNotifyIfNeeded(CloseOutcome outcome) {
        if (outcome != null && outcome.notifyOrderId() != null) {
            notifyService.sendPendingNotification(outcome.notifyOrderId(), outcome.tenantId());
        }
    }

    /**
     * 关闭主流程(当前租户上下文内执行,不在此处发送通知)。
     *
     * @param payNo 支付单号
     * @param admin 是否管理端触发(决定失败抛错还是静默)
     * @return 关闭结果与待通知订单信息
     */
    private CloseOutcome doClose(String payNo, boolean admin) {
        PayOrder order = orderMapper.selectOne(Wrappers.<PayOrder>lambdaQuery().eq(PayOrder::getPayNo, payNo));
        if (order == null) {
            if (admin) {
                throw new BizException(404, "订单不存在");
            }
            return null;
        }
        if (order.getStatus() != null && order.getStatus() == PaymentConstants.ORDER_STATUS_PAID) {
            if (admin) {
                throw BizException.badRequest("订单已支付，不可关闭");
            }
            return null;
        }
        if (order.getStatus() != null && order.getStatus() == PaymentConstants.ORDER_STATUS_CLOSED) {
            if (admin) {
                throw BizException.badRequest("订单已关闭");
            }
            return null;
        }
        List<PayOrderChannel> attempts = channelMapper.selectList(Wrappers.<PayOrderChannel>lambdaQuery()
                .eq(PayOrderChannel::getPayNo, payNo)
                .eq(PayOrderChannel::getStatus, PaymentConstants.ATTEMPT_STATUS_ACTIVE)
                .orderByAsc(PayOrderChannel::getId));
        List<String> channelResults = new ArrayList<>();
        for (PayOrderChannel attempt : attempts) {
            String channelCode = attempt.getChannelCode();
            ChannelCredential credential;
            try {
                credential = configService.requireCredential(channelCode);
            } catch (Exception e) {
                recordCloseFailure(order, channelCode, null, "渠道配置不可用");
                return throwOrNull(admin, "渠道配置不可用，订单保持待支付");
            }
            ChannelResult queryResult;
            try {
                queryResult = channelClient.port(channelCode).queryPayment(new ChannelQueryRequest(
                        channelCode, credential.environment(), payNo, attempt.getTerminal(), credential));
            } catch (Exception e) {
                if (e instanceof ExternalCallException ext) {
                    log.warn("关闭前查单失败 payNo={} channel={}: {}", payNo, channelCode, ext.getMessage());
                }
                stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_QUERY,
                        PaymentConstants.RESULT_FAILED, null, null, null, PaymentSupport.safeMessage(e), null,
                        LocalDateTime.now(), order.getTenantId());
                return throwOrNull(admin, "渠道调用失败，订单保持待支付，请稍后重试");
            }
            boolean transitioned = stateService.applyQueryResult(order, attempt, queryResult,
                    PaymentConstants.RECORD_QUERY, PaymentConstants.RESULT_SUCCESS);
            if (queryResult.state() == ChannelResult.State.PAID) {
                channelResults.add(channelCode + ":PAID");
                return new CloseOutcome(new CloseOrderResultVO(PayOrderStatusName.PAID, channelResults),
                        transitioned ? order.getId() : null, order.getTenantId());
            }
            // 查单确认未支付/已关闭/无单,继续关单
            try {
                ChannelCloseResult closeResult = channelClient.port(channelCode).closePayment(
                        new ChannelCloseRequest(channelCode, credential.environment(), payNo,
                                attempt.getTerminal(), credential));
                if (closeResult.paid()) {
                    // 关单接口返回已支付:再查一次并应用,避免盲目关闭
                    ChannelResult recheck = channelClient.port(channelCode).queryPayment(new ChannelQueryRequest(
                            channelCode, credential.environment(), payNo, attempt.getTerminal(), credential));
                    boolean paidNow = stateService.applyQueryResult(order, attempt, recheck,
                            PaymentConstants.RECORD_QUERY, PaymentConstants.RESULT_SUCCESS);
                    if (recheck.state() == ChannelResult.State.PAID) {
                        channelResults.add(channelCode + ":PAID");
                        return new CloseOutcome(new CloseOrderResultVO(PayOrderStatusName.PAID, channelResults),
                                paidNow ? order.getId() : null, order.getTenantId());
                    }
                    return throwOrNull(admin, "渠道状态异常，订单保持待支付，请稍后重试");
                }
                stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_CLOSE,
                        PaymentConstants.RESULT_SUCCESS, null, queryResult.channelTradeNo(),
                        closeResult.rawStatus(), null, PaymentConstants.ATTEMPT_STATUS_CLOSED, null,
                        order.getTenantId());
                channelResults.add(channelCode + ":CLOSED");
            } catch (Exception e) {
                if (e instanceof ExternalCallException ext) {
                    log.warn("关单失败 payNo={} channel={}: {}", payNo, channelCode, ext.getMessage());
                }
                stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_CLOSE,
                        PaymentConstants.RESULT_FAILED, null, null, null, PaymentSupport.safeMessage(e), null,
                        LocalDateTime.now(), order.getTenantId());
                return throwOrNull(admin, "渠道调用失败，订单保持待支付，请稍后重试");
            }
        }
        int closed = stateService.casClose(order);
        if (closed == 1) {
            return new CloseOutcome(new CloseOrderResultVO(PayOrderStatusName.CLOSED, channelResults), null, null);
        }
        PayOrder latest = orderMapper.selectOne(Wrappers.<PayOrder>lambdaQuery().eq(PayOrder::getPayNo, payNo));
        if (latest != null && latest.getStatus() != null
                && latest.getStatus() == PaymentConstants.ORDER_STATUS_PAID) {
            return new CloseOutcome(new CloseOrderResultVO(PayOrderStatusName.PAID, channelResults), null, null);
        }
        if (latest != null && latest.getStatus() != null
                && latest.getStatus() == PaymentConstants.ORDER_STATUS_CLOSED) {
            return new CloseOutcome(new CloseOrderResultVO(PayOrderStatusName.CLOSED, channelResults), null, null);
        }
        if (admin) {
            throw new BizException(409, "订单状态已变化，请刷新后重试");
        }
        return null;
    }

    /**
     * 渠道调用失败处理:管理端抛 502 业务拒绝,超时任务静默保持待支付。
     *
     * @param admin   是否管理端触发
     * @param message 业务错误文案
     * @return 超时任务返回 null
     */
    private static CloseOutcome throwOrNull(boolean admin, String message) {
        if (admin) {
            throw new BizException(502, message);
        }
        return null;
    }

    /**
     * 记录关单失败摘要。
     *
     * @param order       支付单
     * @param channelCode 渠道代码
     * @param tradeNo     渠道交易号,可空
     * @param message     错误摘要
     */
    private void recordCloseFailure(PayOrder order, String channelCode, String tradeNo, String message) {
        stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_CLOSE,
                PaymentConstants.RESULT_FAILED, null, tradeNo, null, message, null, null,
                order.getTenantId());
    }

    /**
     * 跨租户按支付单号定位订单(仅用于确定归属租户后切上下文加锁)。
     *
     * @param payNo 支付单号
     * @return 订单或 null
     */
    private PayOrder findWithoutTenant(String payNo) {
        return TenantContextHolder.withoutTenant(() -> orderMapper.selectOne(
                Wrappers.<PayOrder>lambdaQuery().eq(PayOrder::getPayNo, payNo)));
    }

    /** 关闭结果与待通知订单信息,避免在订单锁内发送通知造成锁重入失败 */
    private record CloseOutcome(CloseOrderResultVO result, Long notifyOrderId, Long tenantId) {
    }

    /** 关闭结果状态字符串常量(避免依赖 DTO 包外的枚举) */
    private static final class PayOrderStatusName {
        /** 渠道确认已支付 */
        private static final String PAID = "PAID";
        /** 全部渠道确认不可支付 */
        private static final String CLOSED = "CLOSED";
    }
}
