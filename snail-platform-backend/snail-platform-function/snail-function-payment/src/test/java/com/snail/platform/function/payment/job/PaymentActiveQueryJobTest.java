package com.snail.platform.function.payment.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ChannelQueryRequest;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.external.api.PaymentChannelPort;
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
import com.snail.platform.function.payment.support.PaymentTableInfoTestSupport;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * 职责:主动查单调度单测——按 payNo 去重加锁、5 分钟节流跳过、渠道已支付后释放锁再通知。
 */
class PaymentActiveQueryJobTest {

    private PayOrderChannelMapper channelMapper;
    private PayOrderMapper orderMapper;
    private PaymentChannelConfigService configService;
    private PaymentChannelClientFacade channelClient;
    private PaymentChannelPort port;
    private PaymentStateService stateService;
    private PaymentNotifyService notifyService;
    private PaymentOrderLock orderLock;
    private SnailPaymentProperties properties;
    private PaymentActiveQueryJob job;

    private final ChannelCredential credential = new ChannelCredential("ALIPAY", "SANDBOX", "h5", null,
            null, null, null, null, "priv", "pub", null, null);

    @BeforeEach
    void setUp() {
        PaymentTableInfoTestSupport.init(PayOrder.class, PayOrderChannel.class);
        channelMapper = mock(PayOrderChannelMapper.class);
        orderMapper = mock(PayOrderMapper.class);
        configService = mock(PaymentChannelConfigService.class);
        channelClient = mock(PaymentChannelClientFacade.class);
        port = mock(PaymentChannelPort.class);
        stateService = mock(PaymentStateService.class);
        notifyService = mock(PaymentNotifyService.class);
        orderLock = mock(PaymentOrderLock.class);
        properties = new SnailPaymentProperties();
        job = new PaymentActiveQueryJob(channelMapper, orderMapper, configService, channelClient,
                stateService, notifyService, orderLock, properties);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    private PayOrder pendingOrder() {
        PayOrder order = new PayOrder();
        order.setId(100L);
        order.setPayNo("PAY1");
        order.setTenantId(7L);
        order.setStatus(PaymentConstants.ORDER_STATUS_PENDING);
        return order;
    }

    private PayOrderChannel attempt(LocalDateTime lastQueryTime) {
        PayOrderChannel attempt = new PayOrderChannel();
        attempt.setId(1L);
        attempt.setPayNo("PAY1");
        attempt.setChannelCode("ALIPAY");
        attempt.setTerminal("H5");
        attempt.setStatus(PaymentConstants.ATTEMPT_STATUS_ACTIVE);
        attempt.setLastQueryTime(lastQueryTime);
        return attempt;
    }

    @Test
    void scanShouldSkipAttemptQueriedWithinInterval() {
        when(channelMapper.selectActiveQueryCandidates(5, 5, 100))
                .thenReturn(List.of(new ActiveQueryCandidate("PAY1", "ALIPAY", 7L)));
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(orderMapper.selectOne(any())).thenReturn(pendingOrder());
        when(channelMapper.selectList(any())).thenReturn(List.of(attempt(LocalDateTime.now())));
        job.scanAndQuery();
        verify(configService, never()).requireCredential(anyString());
        verify(orderLock).unlock("PAY1", "token");
        verify(notifyService, never()).sendPendingNotification(any(), any());
    }

    @Test
    void scanShouldDeduplicatePayNoAndNotifyAfterUnlock() {
        when(channelMapper.selectActiveQueryCandidates(5, 5, 100))
                .thenReturn(List.of(new ActiveQueryCandidate("PAY1", "ALIPAY", 7L),
                        new ActiveQueryCandidate("PAY1", "ALIPAY", 7L)));
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        PayOrder order = pendingOrder();
        when(orderMapper.selectOne(any())).thenReturn(order);
        PayOrderChannel attempt = attempt(null);
        when(channelMapper.selectList(any())).thenReturn(List.of(attempt));
        when(configService.requireCredential("ALIPAY")).thenReturn(credential);
        when(channelClient.port("ALIPAY")).thenReturn(port);
        when(port.queryPayment(any(ChannelQueryRequest.class))).thenReturn(
                new ChannelResult(ChannelResult.State.PAID, "TRADE1", null, "TRADE_SUCCESS", null));
        when(stateService.applyQueryResult(eq(order), eq(attempt), any(), eq("QUERY"), eq("SUCCESS")))
                .thenReturn(true);
        job.scanAndQuery();
        verify(orderLock, org.mockito.Mockito.times(1)).tryLock("PAY1");
        InOrder inOrder = inOrder(orderLock, notifyService);
        inOrder.verify(orderLock).unlock("PAY1", "token");
        inOrder.verify(notifyService).sendPendingNotification(100L, 7L);
        assertEquals("PAY1", order.getPayNo());
    }
}
