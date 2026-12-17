package com.snail.platform.function.payment.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.service.PaymentCallbackService;
import com.snail.platform.function.payment.support.PaymentCallbackExecutor;
import com.snail.platform.function.payment.support.PaymentConstants;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * 职责:回调入口控制器单测——表单解析、微信时间戳校验、超时/队列满/入口异常失败留痕(含 external_notify_id)。
 */
class PaymentCallbackControllerTest {

    private PaymentCallbackService callbackService;
    private PaymentCallbackExecutor callbackExecutor;
    private PaymentCallbackController controller;

    @BeforeEach
    void setUp() {
        callbackService = mock(PaymentCallbackService.class);
        callbackExecutor = mock(PaymentCallbackExecutor.class);
        controller = new PaymentCallbackController(callbackService, callbackExecutor, new SnailPaymentProperties());
    }

    private MockHttpServletRequest request(String path, String body, String timestamp) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        if (timestamp != null) {
            request.addHeader("wechatpay-timestamp", timestamp);
        }
        return request;
    }

    private static String nowSeconds() {
        return String.valueOf(System.currentTimeMillis() / 1000L);
    }

    @Test
    void parseFormShouldDecodeKeyValuePairs() {
        Map<String, String> params = PaymentCallbackController.parseForm(
                "out_trade_no=PAY1&total_amount=12.34&subject=%E6%B5%8B%E8%AF%95+%E8%AE%A2%E5%8D%95&empty=");
        assertEquals("PAY1", params.get("out_trade_no"));
        assertEquals("12.34", params.get("total_amount"));
        assertEquals("测试 订单", params.get("subject"));
        assertTrue(params.containsKey("empty"));
        assertEquals("", params.get("empty"));
        assertTrue(PaymentCallbackController.parseForm("").isEmpty());
    }

    @Test
    void wechatMissingTimestampShouldRecordExternalNotifyId() throws Exception {
        ResponseEntity<Map<String, String>> response = controller.wechat(
                request("/system/payment/callback/wechat", "{\"id\":\"wx-notify-9\"}", null));
        assertEquals(HttpStatus.BAD_REQUEST.value(), response.getStatusCode().value());
        verify(callbackService).recordUnprocessed("WECHAT", null, "wx-notify-9",
                PaymentConstants.RESULT_BAD_REQUEST, "微信回调时间戳缺失或非法");
    }

    @Test
    void wechatTimeoutShouldRecordExternalNotifyId() throws Exception {
        when(callbackExecutor.execute(any())).thenThrow(new TimeoutException());
        ResponseEntity<Map<String, String>> response = controller.wechat(
                request("/system/payment/callback/wechat", "{\"id\":\"wx-notify-9\"}", nowSeconds()));
        assertEquals(503, response.getStatusCode().value());
        verify(callbackService).recordUnprocessed("WECHAT", null, "wx-notify-9",
                PaymentConstants.RESULT_TIMEOUT, "回调处理超时");
    }

    @Test
    void wechatQueueFullShouldRecordExternalNotifyId() throws Exception {
        when(callbackExecutor.execute(any())).thenThrow(new RejectedExecutionException("full"));
        ResponseEntity<Map<String, String>> response = controller.wechat(
                request("/system/payment/callback/wechat", "{\"id\":\"wx-notify-9\"}", nowSeconds()));
        assertEquals(503, response.getStatusCode().value());
        verify(callbackService).recordUnprocessed("WECHAT", null, "wx-notify-9",
                PaymentConstants.RESULT_QUEUE_FULL, "回调处理队列已满");
    }

    @Test
    void wechatEntryExceptionShouldRecordExternalNotifyId() throws Exception {
        when(callbackExecutor.execute(any())).thenThrow(new IllegalStateException("boom"));
        ResponseEntity<Map<String, String>> response = controller.wechat(
                request("/system/payment/callback/wechat", "{\"id\":\"wx-notify-9\"}", nowSeconds()));
        assertEquals(500, response.getStatusCode().value());
        verify(callbackService).recordUnprocessed("WECHAT", null, "wx-notify-9",
                PaymentConstants.RESULT_FAILED, "回调入口异常");
    }

    @Test
    void alipayTimeoutShouldRecordPayNoAndNotifyId() throws Exception {
        when(callbackExecutor.execute(any())).thenThrow(new TimeoutException());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/system/payment/callback/alipay");
        request.setContentType("application/x-www-form-urlencoded");
        request.setContent("out_trade_no=PAY1&notify_id=raw-1".getBytes(StandardCharsets.UTF_8));
        ResponseEntity<String> response = controller.alipay(request);
        assertEquals("failure", response.getBody());
        verify(callbackService).recordUnprocessed("ALIPAY", "PAY1", "raw-1",
                PaymentConstants.RESULT_TIMEOUT, "回调处理超时");
    }
}
