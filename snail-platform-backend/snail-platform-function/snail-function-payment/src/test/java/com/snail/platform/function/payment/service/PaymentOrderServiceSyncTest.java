package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ChannelQueryRequest;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.api.PaymentChannelPort;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.dto.PayOrderVO;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayChannelRecordMapper;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderIdemMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentOrderLock;
import com.snail.platform.function.payment.support.PaymentTableInfoTestSupport;
import com.snail.platform.function.system.api.TenantBriefPort;
import com.snail.platform.function.system.api.UserBriefPort;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * 职责:管理端同步渠道状态单测——渠道已支付首次跃迁后释放锁再通知、渠道查询失败留痕并返回 502。
 */
class PaymentOrderServiceSyncTest {

    private PayOrderMapper orderMapper;
    private PayOrderChannelMapper channelMapper;
    private PaymentChannelConfigService configService;
    private PaymentChannelClientFacade channelClient;
    private PaymentChannelPort port;
    private PaymentStateService stateService;
    private PaymentNotifyService notifyService;
    private PaymentOrderLock orderLock;
    private PaymentOrderService service;

    private final ChannelCredential credential = new ChannelCredential("ALIPAY", "SANDBOX", "h5", null,
            null, null, null, null, "priv", "pub", null, null);

    @BeforeEach
    void setUp() {
        PaymentTableInfoTestSupport.init(PayOrder.class, PayOrderChannel.class);
        orderMapper = mock(PayOrderMapper.class);
        channelMapper = mock(PayOrderChannelMapper.class);
        configService = mock(PaymentChannelConfigService.class);
        channelClient = mock(PaymentChannelClientFacade.class);
        port = mock(PaymentChannelPort.class);
        stateService = mock(PaymentStateService.class);
        notifyService = mock(PaymentNotifyService.class);
        orderLock = mock(PaymentOrderLock.class);
        service = new PaymentOrderService(orderMapper, mock(PayOrderIdemMapper.class), channelMapper,
                mock(PayChannelRecordMapper.class), configService, channelClient, stateService,
                notifyService, mock(PaymentCloseService.class), orderLock, mock(UserBriefPort.class),
                mock(TenantBriefPort.class), new SnailPaymentProperties());
        when(configService.requireCredential("ALIPAY")).thenReturn(credential);
        when(channelClient.port("ALIPAY")).thenReturn(port);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    private PayOrder order(int status) {
        PayOrder order = new PayOrder();
        order.setId(100L);
        order.setPayNo("PAY1");
        order.setTenantId(7L);
        order.setTitle("测试订单");
        order.setAmount(100L);
        order.setStatus(status);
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
    void syncPaidShouldUnlockThenNotifyOnce() {
        PayOrder pending = order(PaymentConstants.ORDER_STATUS_PENDING);
        PayOrder paid = order(PaymentConstants.ORDER_STATUS_PAID);
        when(orderMapper.selectOne(any())).thenReturn(pending, pending, paid);
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        PayOrderChannel attempt = attempt();
        when(channelMapper.selectList(any())).thenReturn(List.of(attempt));
        when(port.queryPayment(any(ChannelQueryRequest.class))).thenReturn(
                new ChannelResult(ChannelResult.State.PAID, "TRADE1", null, "TRADE_SUCCESS", null));
        when(stateService.applyQueryResult(eq(pending), eq(attempt), any(), eq("SYNC"), eq("SUCCESS")))
                .thenReturn(true);
        PayOrderVO result = service.syncOrder("PAY1");
        assertEquals("PAID", result.status());
        InOrder inOrder = inOrder(orderLock, notifyService);
        inOrder.verify(orderLock).unlock("PAY1", "token");
        inOrder.verify(notifyService).sendPendingNotification(100L, 7L);
    }

    @Test
    void syncChannelFailureShouldRecordAndThrow502WithoutNotify() {
        PayOrder pending = order(PaymentConstants.ORDER_STATUS_PENDING);
        when(orderMapper.selectOne(any())).thenReturn(pending, pending);
        when(orderLock.tryLock("PAY1")).thenReturn("token");
        when(channelMapper.selectList(any())).thenReturn(List.of(attempt()));
        when(port.queryPayment(any(ChannelQueryRequest.class)))
                .thenThrow(new ExternalCallException("alipay", "query", "timeout"));
        BizException error = assertThrows(BizException.class, () -> service.syncOrder("PAY1"));
        assertEquals(502, error.getCode());
        verify(stateService).recordResult(eq(pending), isNull(), eq("ALIPAY"), eq("SYNC"), eq("FAILED"),
                isNull(), isNull(), isNull(), anyString(), isNull(), any(), eq(7L));
        verify(orderLock).unlock("PAY1", "token");
        verify(notifyService, never()).sendPendingNotification(any(), any());
    }
}
