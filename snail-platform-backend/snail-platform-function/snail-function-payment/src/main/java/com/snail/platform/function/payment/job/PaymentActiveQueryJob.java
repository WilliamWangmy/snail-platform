package com.snail.platform.function.payment.job;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ChannelQueryRequest;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.dto.ActiveQueryCandidate;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.service.PaymentChannelClientFacade;
import com.snail.platform.function.payment.service.PaymentChannelConfigService;
import com.snail.platform.function.payment.service.PaymentNotifyService;
import com.snail.platform.function.payment.service.PaymentStateService;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentOrderLock;
import com.snail.platform.function.payment.support.PaymentSupport;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 职责:主动查单补偿调度——每 2 分钟扫描 pay_order_channel(进行中且关联待支付订单、创建满 5 分钟、
 * 距上次查单满 5 分钟)按批 100 取候选,按 payNo 去重逐单加锁,查询该单各到期尝试并更新 last_query_time;
 * 渠道确认已支付即应用并触发一次通知,失败仅记录留待下次。
 */
@Component
public class PaymentActiveQueryJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentActiveQueryJob.class);

    private final PayOrderChannelMapper channelMapper;
    private final PayOrderMapper orderMapper;
    private final PaymentChannelConfigService configService;
    private final PaymentChannelClientFacade channelClient;
    private final PaymentStateService stateService;
    private final PaymentNotifyService notifyService;
    private final PaymentOrderLock orderLock;
    private final SnailPaymentProperties properties;

    /** 注入查单所需依赖。 */
    public PaymentActiveQueryJob(PayOrderChannelMapper channelMapper, PayOrderMapper orderMapper,
                                 PaymentChannelConfigService configService,
                                 PaymentChannelClientFacade channelClient, PaymentStateService stateService,
                                 PaymentNotifyService notifyService, PaymentOrderLock orderLock,
                                 SnailPaymentProperties properties) {
        this.channelMapper = channelMapper;
        this.orderMapper = orderMapper;
        this.configService = configService;
        this.channelClient = channelClient;
        this.stateService = stateService;
        this.notifyService = notifyService;
        this.orderLock = orderLock;
        this.properties = properties;
    }

    /** 固定延迟触发:扫描候选并按 payNo 去重后逐单主动查单 */
    @Scheduled(fixedDelayString = "${snail.payment.active-query-delay-ms:120000}")
    public void scanAndQuery() {
        List<ActiveQueryCandidate> candidates;
        try {
            candidates = TenantContextHolder.withoutTenant(() -> channelMapper.selectActiveQueryCandidates(
                    properties.getActiveQueryMinAgeMinutes(), properties.getActiveQueryIntervalMinutes(),
                    properties.getActiveQueryBatch()));
        } catch (Exception e) {
            log.warn("主动查单候选扫描失败: {}", e.getMessage());
            return;
        }
        Map<String, Long> byPayNo = new LinkedHashMap<>();
        for (ActiveQueryCandidate candidate : candidates) {
            byPayNo.putIfAbsent(candidate.payNo(), candidate.tenantId());
        }
        for (Map.Entry<String, Long> entry : byPayNo.entrySet()) {
            String payNo = entry.getKey();
            Long tenantId = entry.getValue();
            String token = orderLock.tryLock(payNo);
            if (token == null) {
                continue;
            }
            Long notifyOrderId = null;
            try {
                notifyOrderId = TenantContextHolder.asTenant(tenantId, () -> queryOrder(payNo));
            } catch (Exception e) {
                log.warn("主动查单处理失败 payNo={}: {}", payNo, PaymentSupport.safeMessage(e));
            } finally {
                orderLock.unlock(payNo, token);
            }
            if (notifyOrderId != null) {
                // 通知服务内部会再次抢同一把支付单锁,必须在释放查单订单锁后发送
                notifyService.sendPendingNotification(notifyOrderId, tenantId);
            }
        }
    }

    /**
     * 当前租户上下文内查单:只处理仍待支付且到期节流的渠道尝试。
     *
     * @param payNo 支付单号
     * @return 发生首次已支付跃迁时返回订单主键待锁外通知,否则 null
     */
    private Long queryOrder(String payNo) {
        PayOrder order = orderMapper.selectOne(Wrappers.<PayOrder>lambdaQuery().eq(PayOrder::getPayNo, payNo));
        if (order == null || order.getStatus() == null
                || order.getStatus() != PaymentConstants.ORDER_STATUS_PENDING) {
            return null;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(properties.getActiveQueryIntervalMinutes());
        List<PayOrderChannel> attempts = channelMapper.selectList(Wrappers.<PayOrderChannel>lambdaQuery()
                .eq(PayOrderChannel::getPayNo, payNo)
                .eq(PayOrderChannel::getStatus, PaymentConstants.ATTEMPT_STATUS_ACTIVE)
                .orderByAsc(PayOrderChannel::getId));
        for (PayOrderChannel attempt : attempts) {
            if (attempt.getLastQueryTime() != null && attempt.getLastQueryTime().isAfter(cutoff)) {
                continue;
            }
            String channelCode = attempt.getChannelCode();
            ChannelCredential credential;
            try {
                credential = configService.requireCredential(channelCode);
            } catch (Exception e) {
                stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_QUERY,
                        PaymentConstants.RESULT_FAILED, null, null, null, "渠道配置不可用",
                        null, LocalDateTime.now(), order.getTenantId());
                continue;
            }
            ChannelResult result;
            try {
                result = channelClient.port(channelCode).queryPayment(new ChannelQueryRequest(
                        channelCode, credential.environment(), payNo, attempt.getTerminal(), credential));
            } catch (ExternalCallException e) {
                log.warn("主动查单失败 payNo={} channel={}: {}", payNo, channelCode, e.getMessage());
                stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_QUERY,
                        PaymentConstants.RESULT_FAILED, null, null, null, PaymentSupport.safeMessage(e),
                        null, LocalDateTime.now(), order.getTenantId());
                continue;
            }
            boolean transitioned = stateService.applyQueryResult(order, attempt, result,
                    PaymentConstants.RECORD_QUERY, PaymentConstants.RESULT_SUCCESS);
            if (result.state() == ChannelResult.State.PAID) {
                return transitioned ? order.getId() : null;
            }
        }
        return null;
    }
}
