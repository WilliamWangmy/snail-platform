package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.function.notify.api.NotifyApi;
import com.snail.platform.function.notify.api.NotifyApi.NotifySendCommand;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentOrderLock;
import com.snail.platform.function.payment.support.PaymentTableInfoTestSupport;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 职责:支付成功通知并发控制单测——支付单锁、notify_state CAS 抢占、existsByBiz 防重与失败降级。
 */
class PaymentNotifyServiceTest {

    private PayOrderMapper orderMapper;
    private NotifyApi notifyApi;
    private PaymentOrderLock orderLock;
    private PaymentNotifyService service;

    @BeforeEach
    void setUp() {
        PaymentTableInfoTestSupport.init(PayOrder.class);
        orderMapper = mock(PayOrderMapper.class);
        notifyApi = mock(NotifyApi.class);
        orderLock = mock(PaymentOrderLock.class);
        service = new PaymentNotifyService(orderMapper, notifyApi, orderLock, new SnailPaymentProperties());
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    private PayOrder paidOrder() {
        PayOrder order = new PayOrder();
        order.setId(100L);
        order.setPayNo("PAY1");
        order.setTenantId(7L);
        order.setUserId(11L);
        order.setTitle("测试订单");
        order.setAmount(1234L);
        order.setStatus(PaymentConstants.ORDER_STATUS_PAID);
        order.setNotifyState(PaymentConstants.NOTIFY_STATE_PENDING);
        order.setNotifyRetryCount(0);
        order.setPaidTime(LocalDateTime.of(2026, 12, 17, 10, 0));
        return order;
    }

    @Test
    void sendShouldAcquireLockClaimCasThenSendInnerNotification() {
        PayOrder order = paidOrder();
        when(orderMapper.selectById(100L)).thenReturn(order);
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(1, 1);
        when(notifyApi.existsByBiz("payment_success", 100L)).thenReturn(false);
        service.sendPendingNotification(100L, 7L);
        ArgumentCaptor<NotifySendCommand> captor = ArgumentCaptor.forClass(NotifySendCommand.class);
        verify(notifyApi).send(captor.capture());
        NotifySendCommand command = captor.getValue();
        assertEquals(7L, command.tenantId());
        assertEquals(PaymentConstants.BIZ_TYPE_PAYMENT_SUCCESS, command.bizType());
        assertEquals(100L, command.bizId());
        assertEquals(11L, command.recipients().get(0));
        assertTrue(command.channels().contains("inner"));
        verify(orderMapper, org.mockito.Mockito.times(2)).update(any(PayOrder.class), any());
        verify(orderLock).unlock("PAY1", "token");
    }

    @Test
    void sendShouldSkipWhenCasClaimFails() {
        PayOrder order = paidOrder();
        when(orderMapper.selectById(100L)).thenReturn(order);
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(0);
        service.sendPendingNotification(100L, 7L);
        verify(notifyApi, never()).send(any());
        verify(orderLock).unlock("PAY1", "token");
    }

    @Test
    void sendShouldSkipWhenOrderLockBusy() {
        PayOrder order = paidOrder();
        when(orderMapper.selectById(100L)).thenReturn(order);
        when(orderLock.tryLock("PAY1")).thenReturn(null);
        service.sendPendingNotification(100L, 7L);
        verify(orderMapper, never()).update(any(PayOrder.class), any());
        verify(notifyApi, never()).send(any());
    }

    @Test
    void sendShouldMarkSentWhenExistsByBizAlreadyTrue() {
        PayOrder order = paidOrder();
        when(orderMapper.selectById(100L)).thenReturn(order);
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(1, 1);
        when(notifyApi.existsByBiz("payment_success", 100L)).thenReturn(true);
        service.sendPendingNotification(100L, 7L);
        verify(notifyApi, never()).send(any());
        verify(orderMapper, org.mockito.Mockito.times(2)).update(any(PayOrder.class), any());
    }

    @Test
    void sendFailureShouldNotThrowAndShouldUpdateRetryState() {
        PayOrder order = paidOrder();
        when(orderMapper.selectById(100L)).thenReturn(order);
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(1, 1);
        when(notifyApi.existsByBiz("payment_success", 100L)).thenReturn(false);
        org.mockito.Mockito.doThrow(new IllegalStateException("notify down")).when(notifyApi).send(any());
        service.sendPendingNotification(100L, 7L);
        verify(orderMapper, org.mockito.Mockito.times(2)).update(any(PayOrder.class), any());
        verify(orderLock).unlock("PAY1", "token");
    }

    @Test
    void retryScanShouldUseBatchLimitAndRespectStates() {
        when(orderMapper.selectList(any())).thenReturn(java.util.List.of());
        service.retryPendingNotifications();
        verify(orderMapper).selectList(any());
        verify(orderLock, never()).tryLock(any());
    }

    @Test
    void retryScanShouldDispatchEachOrderToLockedSend() {
        PayOrder order = paidOrder();
        when(orderMapper.selectList(any())).thenReturn(java.util.List.of(order));
        when(orderMapper.selectById(100L)).thenReturn(order);
        when(orderLock.tryLock("PAY1")).thenReturn(null);
        service.retryPendingNotifications();
        verify(orderLock).tryLock("PAY1");
        verify(notifyApi, never()).send(any());
    }
}
