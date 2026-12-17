package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.ChannelCloseRequest;
import com.snail.platform.function.external.api.ChannelCloseResult;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ChannelQueryRequest;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.api.PaymentChannelPort;
import com.snail.platform.function.payment.dto.CloseOrderResultVO;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentOrderLock;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * 职责:支付单关闭编排单测——关闭前查单已支付、全部渠道关闭后 CAS 关闭、渠道失败保待支付与锁外通知顺序。
 */
class PaymentCloseServiceTest {

    private PayOrderMapper orderMapper;
    private PayOrderChannelMapper channelMapper;
    private PaymentChannelConfigService configService;
    private PaymentChannelClientFacade channelClient;
    private PaymentChannelPort port;
    private PaymentStateService stateService;
    private PaymentNotifyService notifyService;
    private PaymentOrderLock orderLock;
    private PaymentCloseService service;

    private final ChannelCredential credential = new ChannelCredential("ALIPAY", "SANDBOX", "app", null,
            null, null, null, null, null, "pub", null, null);

    @BeforeEach
    void setUp() {
        orderMapper = mock(PayOrderMapper.class);
        channelMapper = mock(PayOrderChannelMapper.class);
        configService = mock(PaymentChannelConfigService.class);
        channelClient = mock(PaymentChannelClientFacade.class);
        port = mock(PaymentChannelPort.class);
        stateService = mock(PaymentStateService.class);
        notifyService = mock(PaymentNotifyService.class);
        orderLock = mock(PaymentOrderLock.class);
        service = new PaymentCloseService(orderMapper, channelMapper, configService, channelClient,
                stateService, notifyService, orderLock);
        when(configService.requireCredential("ALIPAY")).thenReturn(credential);
        when(channelClient.port("ALIPAY")).thenReturn(port);
    }

    @AfterEach
    void tearDown() {
        com.snail.platform.framework.core.context.TenantContextHolder.clear();
    }

    private PayOrder order() {
        PayOrder order = new PayOrder();
        order.setId(100L);
        order.setPayNo("PAY1");
        order.setTenantId(7L);
        order.setStatus(PaymentConstants.ORDER_STATUS_PENDING);
        return order;
    }

    private PayOrderChannel attempt() {
        PayOrderChannel attempt = new PayOrderChannel();
        attempt.setId(1L);
        attempt.setPayNo("PAY1");
        attempt.setChannelCode("ALIPAY");
        attempt.setTerminal("H5");
        attempt.setStatus(PaymentConstants.ATTEMPT_STATUS_ACTIVE);
        return attempt;
    }

    @Test
    void closeAdminShouldApplyPaidNotifyAfterUnlock() {
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(channelMapper.selectList(any())).thenReturn(List.of(attempt()));
        when(port.queryPayment(any(ChannelQueryRequest.class))).thenReturn(
                new ChannelResult(ChannelResult.State.PAID, "TRADE1", null, "TRADE_SUCCESS", null));
        when(stateService.applyQueryResult(any(), any(), any(), eq("QUERY"), eq("SUCCESS"))).thenReturn(true);
        CloseOrderResultVO result = service.closeByAdmin("PAY1");
        assertEquals("PAID", result.status());
        InOrder order = inOrder(orderLock, notifyService);
        order.verify(orderLock).unlock("PAY1", "token");
        order.verify(notifyService).sendPendingNotification(100L, 7L);
    }

    @Test
    void closeAdminShouldCloseOrderWhenAllChannelsClosed() {
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(channelMapper.selectList(any())).thenReturn(List.of(attempt()));
        when(port.queryPayment(any(ChannelQueryRequest.class))).thenReturn(
                new ChannelResult(ChannelResult.State.PENDING, null, null, "WAIT_BUYER_PAY", null));
        when(port.closePayment(any(ChannelCloseRequest.class))).thenReturn(ChannelCloseResult.closed("SUCCESS"));
        when(stateService.applyQueryResult(any(), any(), any(), eq("QUERY"), eq("SUCCESS"))).thenReturn(false);
        when(stateService.casClose(any())).thenReturn(1);
        CloseOrderResultVO result = service.closeByAdmin("PAY1");
        assertEquals("CLOSED", result.status());
        verify(stateService).recordResult(any(), eq(null), eq("ALIPAY"), eq("CLOSE"), eq("SUCCESS"),
                eq(null), eq(null), eq("SUCCESS"), eq(null), eq(PaymentConstants.ATTEMPT_STATUS_CLOSED),
                eq(null), eq(7L));
        verify(notifyService, never()).sendPendingNotification(any(), any());
        verify(orderLock).unlock("PAY1", "token");
    }

    @Test
    void closeAdminShouldKeepPendingWhenChannelQueryFails() {
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(channelMapper.selectList(any())).thenReturn(List.of(attempt()));
        when(port.queryPayment(any(ChannelQueryRequest.class)))
                .thenThrow(new ExternalCallException("alipay", "query-payment", "timeout"));
        BizException error = assertThrows(BizException.class, () -> service.closeByAdmin("PAY1"));
        assertEquals(502, error.getCode());
        verify(stateService).recordResult(any(), eq(null), eq("ALIPAY"), eq("QUERY"), eq("FAILED"),
                eq(null), eq(null), eq(null), anyString(), eq(null), any(), eq(7L));
        verify(stateService, never()).casClose(any());
        verify(orderLock).unlock("PAY1", "token");
    }

    @Test
    void closeTimeoutShouldSkipWhenLockBusy() {
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(orderLock.tryLock("PAY1")).thenReturn(null);
        service.closeByTimeout("PAY1");
        verify(orderMapper, org.mockito.Mockito.times(1)).selectOne(any());
        verify(stateService, never()).casClose(any());
    }
}
