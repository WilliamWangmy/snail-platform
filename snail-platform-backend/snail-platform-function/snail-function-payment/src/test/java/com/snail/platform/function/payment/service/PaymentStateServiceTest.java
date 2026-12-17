package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.payment.entity.PayChannelRecord;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayChannelRecordMapper;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentTableInfoTestSupport;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 职责:支付状态服务单测——成功记录 notify_id 唯一键写入、支付单 CAS 跃迁条件、失败记录保持 notify_id=NULL
 * 且保留 external_notify_id 与租户快照。
 */
class PaymentStateServiceTest {

    private PayOrderMapper orderMapper;
    private PayOrderChannelMapper channelMapper;
    private PayChannelRecordMapper recordMapper;
    private PaymentStateService service;

    @BeforeEach
    void setUp() {
        PaymentTableInfoTestSupport.init(PayOrder.class, PayOrderChannel.class, PayChannelRecord.class);
        orderMapper = mock(PayOrderMapper.class);
        channelMapper = mock(PayOrderChannelMapper.class);
        recordMapper = mock(PayChannelRecordMapper.class);
        service = new PaymentStateService(orderMapper, channelMapper, recordMapper);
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
        attempt.setPayNo("PAY1");
        attempt.setChannelCode("ALIPAY");
        attempt.setTerminal("H5");
        return attempt;
    }

    @Test
    void applyPaidShouldInsertSuccessRecordWithNotifyIdAndReturnTransition() {
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(1);
        boolean transitioned = service.applyPaid(order(), "ALIPAY", "TRADE1",
                LocalDateTime.of(2026, 12, 17, 10, 0), "NOTIFY", "TRADE_SUCCESS", "notify-1", "ext-1");
        assertTrue(transitioned);
        ArgumentCaptor<PayChannelRecord> captor = ArgumentCaptor.forClass(PayChannelRecord.class);
        verify(recordMapper).insert(captor.capture());
        PayChannelRecord record = captor.getValue();
        assertEquals("notify-1", record.getNotifyId());
        assertEquals("ext-1", record.getExternalNotifyId());
        assertEquals(PaymentConstants.RESULT_SUCCESS, record.getProcessResult());
        assertEquals(7L, record.getTenantId());
        verify(channelMapper).update(any(PayOrderChannel.class), any());
    }

    @Test
    void applyPaidShouldReturnFalseWhenStatusAlreadyPaid() {
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(0);
        assertFalse(service.applyPaid(order(), "ALIPAY", "TRADE1", null, "QUERY", "TRADE_SUCCESS",
                null, null));
    }

    @Test
    void applyPaidShouldAllowClosedOrderTransitionOnLateSuccess() {
        PayOrder closed = order();
        closed.setStatus(PaymentConstants.ORDER_STATUS_CLOSED);
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(1);
        assertTrue(service.applyPaid(closed, "ALIPAY", "TRADE1", null, "NOTIFY", "TRADE_SUCCESS",
                "notify-late", "ext-late"));
        ArgumentCaptor<PayChannelRecord> captor = ArgumentCaptor.forClass(PayChannelRecord.class);
        verify(recordMapper).insert(captor.capture());
        assertEquals("notify-late", captor.getValue().getNotifyId());
    }

    @Test
    void applyQueryResultPaidShouldUpdateOrderAndReturnTransition() {
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(1);
        ChannelResult result = new ChannelResult(ChannelResult.State.PAID, "TRADE1", null,
                "TRADE_SUCCESS", null);
        boolean transitioned = service.applyQueryResult(order(), attempt(), result, "QUERY", "SUCCESS");
        assertTrue(transitioned);
        ArgumentCaptor<PayChannelRecord> captor = ArgumentCaptor.forClass(PayChannelRecord.class);
        verify(recordMapper).insert(captor.capture());
        assertNull(captor.getValue().getNotifyId());
        assertEquals("TRADE1", captor.getValue().getChannelTradeNo());
    }

    @Test
    void recordResultShouldKeepNotifyIdNullAndStoreExternalAudit() {
        service.recordResult(null, "PAY1", "WECHAT", "NOTIFY", "TIMEOUT", "wx-1", null, null,
                "timeout", null, null, 7L);
        ArgumentCaptor<PayChannelRecord> captor = ArgumentCaptor.forClass(PayChannelRecord.class);
        verify(recordMapper).insert(captor.capture());
        PayChannelRecord record = captor.getValue();
        assertNull(record.getNotifyId());
        assertEquals("wx-1", record.getExternalNotifyId());
        assertEquals("timeout", record.getErrorMessage());
        assertEquals(7L, record.getTenantId());
        verify(channelMapper, never()).update(any(PayOrderChannel.class), any());
    }

    @Test
    void casCloseShouldReturnMapperAffectedRows() {
        when(orderMapper.update(any(PayOrder.class), any())).thenReturn(1);
        assertEquals(1, service.casClose(order()));
    }
}
