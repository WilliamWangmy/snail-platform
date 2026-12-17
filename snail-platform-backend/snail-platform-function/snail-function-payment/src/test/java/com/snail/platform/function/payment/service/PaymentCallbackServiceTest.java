package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.function.external.api.ChannelCreateResult;
import com.snail.platform.function.external.api.ChannelNotification;
import com.snail.platform.function.external.api.ChannelNotifyRequest;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.api.PaymentChannelPort;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.mapper.PayChannelRecordMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 职责:回调处理服务单测——验签失败/业务金额校验失败/重复成功记录/成功跃迁通知/非成功状态忽略与失败留痕。
 */
class PaymentCallbackServiceTest {

    private PayOrderMapper orderMapper;
    private PayChannelRecordMapper recordMapper;
    private PaymentChannelConfigService configService;
    private PaymentChannelClientFacade channelClient;
    private PaymentChannelPort port;
    private PaymentStateService stateService;
    private PaymentNotifyService notifyService;
    private PaymentCallbackService service;

    private final ChannelCredential credential = new ChannelCredential("ALIPAY", "SANDBOX", "app-1",
            null, null, null, null, null, null, "pub", null, null);

    @BeforeEach
    void setUp() {
        orderMapper = mock(PayOrderMapper.class);
        recordMapper = mock(PayChannelRecordMapper.class);
        configService = mock(PaymentChannelConfigService.class);
        channelClient = mock(PaymentChannelClientFacade.class);
        port = mock(PaymentChannelPort.class);
        stateService = mock(PaymentStateService.class);
        notifyService = mock(PaymentNotifyService.class);
        service = new PaymentCallbackService(orderMapper, recordMapper, configService, channelClient,
                stateService, notifyService);
        when(configService.requireCredential(anyString())).thenReturn(credential);
        when(channelClient.port(anyString())).thenReturn(port);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    private PayOrder order() {
        PayOrder order = new PayOrder();
        order.setId(100L);
        order.setPayNo("PAY1");
        order.setTenantId(7L);
        order.setAmount(1234L);
        order.setCurrency("CNY");
        order.setStatus(PaymentConstants.ORDER_STATUS_PENDING);
        return order;
    }

    private ChannelNotification notification(boolean success, long amountFen) {
        return new ChannelNotification("ALIPAY", "PAY1", "TRADE1", amountFen, "CNY",
                LocalDateTime.of(2026, 12, 17, 10, 0), success, "TRADE_SUCCESS",
                "notify-1", "notify-1", "app-1", null);
    }

    @Test
    void processAlipayShouldApplyPaidAndNotifyOnce() {
        when(port.parseNotification(any(ChannelNotifyRequest.class))).thenReturn(notification(true, 1234L));
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(recordMapper.selectCount(any())).thenReturn(0L);
        when(stateService.applyPaid(any(), eq("ALIPAY"), eq("TRADE1"), any(), eq("NOTIFY"),
                eq("TRADE_SUCCESS"), eq("notify-1"), eq("notify-1"))).thenReturn(true);
        PaymentCallbackService.CallbackResult result = service.processAlipay(Map.of("out_trade_no", "PAY1"));
        assertTrue(result.success());
        verify(stateService).applyPaid(any(), eq("ALIPAY"), eq("TRADE1"), any(), eq("NOTIFY"),
                eq("TRADE_SUCCESS"), eq("notify-1"), eq("notify-1"));
        verify(notifyService).sendPendingNotification(100L, 7L);
    }

    @Test
    void processAlipayShouldSkipDuplicateSuccessRecord() {
        when(port.parseNotification(any(ChannelNotifyRequest.class))).thenReturn(notification(true, 1234L));
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(recordMapper.selectCount(any())).thenReturn(1L);
        PaymentCallbackService.CallbackResult result = service.processAlipay(Map.of("out_trade_no", "PAY1"));
        assertTrue(result.success());
        verify(stateService, never()).applyPaid(any(), anyString(), any(), any(), anyString(),
                any(), any(), any());
        verify(notifyService, never()).sendPendingNotification(any(), any());
    }

    @Test
    void processAlipayShouldNotNotifyWhenOrderAlreadyPaid() {
        when(port.parseNotification(any(ChannelNotifyRequest.class))).thenReturn(notification(true, 1234L));
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(recordMapper.selectCount(any())).thenReturn(0L);
        when(stateService.applyPaid(any(), eq("ALIPAY"), eq("TRADE1"), any(), eq("NOTIFY"),
                eq("TRADE_SUCCESS"), eq("notify-1"), eq("notify-1"))).thenReturn(false);
        PaymentCallbackService.CallbackResult result = service.processAlipay(Map.of("out_trade_no", "PAY1"));
        assertTrue(result.success());
        verify(notifyService, never()).sendPendingNotification(any(), any());
    }

    @Test
    void processAlipayShouldTreatConcurrentUniqueKeyConflictAsSuccess() {
        when(port.parseNotification(any(ChannelNotifyRequest.class))).thenReturn(notification(true, 1234L));
        when(orderMapper.selectOne(any())).thenReturn(order());
        when(recordMapper.selectCount(any())).thenReturn(0L);
        when(stateService.applyPaid(any(), eq("ALIPAY"), eq("TRADE1"), any(), eq("NOTIFY"),
                eq("TRADE_SUCCESS"), eq("notify-1"), eq("notify-1")))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("duplicate"));
        PaymentCallbackService.CallbackResult result = service.processAlipay(Map.of("out_trade_no", "PAY1"));
        assertTrue(result.success());
        verify(notifyService, never()).sendPendingNotification(any(), any());
    }

    @Test
    void processAlipayShouldRejectAmountMismatch() {
        when(port.parseNotification(any(ChannelNotifyRequest.class))).thenReturn(notification(true, 999L));
        when(orderMapper.selectOne(any())).thenReturn(order());
        PaymentCallbackService.CallbackResult result = service.processAlipay(Map.of("out_trade_no", "PAY1"));
        assertFalse(result.success());
        verify(stateService).recordResult(any(), isNull(), eq("ALIPAY"), eq("NOTIFY"),
                eq(PaymentConstants.RESULT_BUSINESS_FAILED), eq("notify-1"), eq("TRADE1"),
                eq("TRADE_SUCCESS"), eq("金额不一致"), isNull(), isNull(), eq(7L));
        verify(stateService, never()).applyPaid(any(), anyString(), any(), any(), anyString(),
                any(), any(), any());
    }

    @Test
    void processAlipayShouldRecordSignFailureWithExternalNotifyId() {
        when(port.parseNotification(any(ChannelNotifyRequest.class)))
                .thenThrow(new ExternalCallException("alipay", "sign-verify", "验签失败"));
        PaymentCallbackService.CallbackResult result = service.processAlipay(
                Map.of("out_trade_no", "PAY1", "notify_id", "raw-1"));
        assertFalse(result.success());
        verify(stateService).recordResult(isNull(), eq("PAY1"), eq("ALIPAY"), eq("NOTIFY"),
                eq(PaymentConstants.RESULT_SIGN_FAILED), eq("raw-1"), isNull(), isNull(),
                eq("支付宝通知校验/解析失败"), isNull(), isNull(), isNull());
    }

    @Test
    void processAlipayShouldIgnoreNonSuccessTradeStatus() {
        when(port.parseNotification(any(ChannelNotifyRequest.class))).thenReturn(notification(false, 1234L));
        when(orderMapper.selectOne(any())).thenReturn(order());
        PaymentCallbackService.CallbackResult result = service.processAlipay(Map.of("out_trade_no", "PAY1"));
        assertTrue(result.success());
        verify(stateService).recordResult(any(), isNull(), eq("ALIPAY"), eq("NOTIFY"),
                eq(PaymentConstants.RESULT_IGNORED), eq("notify-1"), eq("TRADE1"), eq("TRADE_SUCCESS"),
                isNull(), isNull(), isNull(), eq(7L));
        verify(stateService, never()).applyPaid(any(), anyString(), any(), any(), anyString(),
                any(), any(), any());
    }

    @Test
    void processWechatFailureShouldKeepExternalNotifyIdForAudit() {
        when(port.parseNotification(any(ChannelNotifyRequest.class)))
                .thenThrow(new ExternalCallException("wechatpay", "parse-notification", "外层通知 id 为空"));
        PaymentCallbackService.CallbackResult result = service.processWechat(
                "{\"id\":\"wx-notify-9\",\"event_type\":\"TRANSACTION.SUCCESS\"}", Map.of());
        assertFalse(result.success());
        ArgumentCaptor<String> ext = ArgumentCaptor.forClass(String.class);
        verify(stateService).recordResult(isNull(), isNull(), eq("WECHAT"), eq("NOTIFY"),
                eq(PaymentConstants.RESULT_PARSE_FAILED), ext.capture(), isNull(), isNull(),
                eq("微信通知校验/解析失败"), isNull(), isNull(), isNull());
        assertEquals("wx-notify-9", ext.getValue());
        assertEquals("wx-notify-9", PaymentCallbackService.bestEffortWechatNotifyId("{\"id\":\"wx-notify-9\"}"));
    }

    @Test
    void wechatParseShouldReturnUnsupportedResultWhenPortThrows() {
        PaymentChannelPort wechatPort = mock(PaymentChannelPort.class);
        when(channelClient.port("WECHAT")).thenReturn(wechatPort);
        when(configService.requireCredential("WECHAT")).thenReturn(
                new ChannelCredential("WECHAT", "PROD", null, null, null, null, null, null,
                        null, null, null, null));
        when(wechatPort.parseNotification(any())).thenThrow(
                new ExternalCallException("wechatpay", "sign-verify", "微信通知验签失败"));
        PaymentCallbackService.CallbackResult result = service.processWechat("{}", Map.of());
        assertFalse(result.success());
        verify(stateService).recordResult(isNull(), isNull(), eq("WECHAT"), eq("NOTIFY"),
                eq(PaymentConstants.RESULT_SIGN_FAILED), isNull(), isNull(), isNull(),
                eq("微信通知校验/解析失败"), isNull(), isNull(), isNull());
    }

    @Test
    void processAlipayShouldRejectWhenOrderMissing() {
        when(port.parseNotification(any(ChannelNotifyRequest.class))).thenReturn(notification(true, 1234L));
        when(orderMapper.selectOne(any())).thenReturn(null);
        PaymentCallbackService.CallbackResult result = service.processAlipay(Map.of("out_trade_no", "PAY1"));
        assertFalse(result.success());
        verify(stateService).recordResult(isNull(), eq("PAY1"), eq("ALIPAY"), eq("NOTIFY"),
                eq(PaymentConstants.RESULT_ORDER_NOT_FOUND), eq("notify-1"), isNull(), isNull(),
                eq("订单不存在"), isNull(), isNull(), isNull());
    }

    @Test
    void channelCreateResultSmoke() {
        // 复用 external 统一载荷类型，确保回调测试依赖的契约可用
        assertEquals("H5_REDIRECT", ChannelCreateResult.h5Redirect("url").payloadType());
    }
}
