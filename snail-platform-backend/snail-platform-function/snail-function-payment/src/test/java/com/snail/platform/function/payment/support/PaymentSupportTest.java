package com.snail.platform.function.payment.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * 职责:支付共享工具单测——URL 参数拼接(普通/hash 路由)、异常摘要、表单值提取与空白归一。
 */
class PaymentSupportTest {

    @Test
    void appendQueryParamShouldHandleNormalAndHashRoutes() {
        assertEquals("https://pay.example.com/result?payNo=PAY1",
                PaymentSupport.appendQueryParam("https://pay.example.com/result", "payNo", "PAY1"));
        assertEquals("https://pay.example.com/result?x=1&payNo=PAY1",
                PaymentSupport.appendQueryParam("https://pay.example.com/result?x=1", "payNo", "PAY1"));
        assertEquals("http://localhost:8003/#/pages/payment/result?payNo=PAY1",
                PaymentSupport.appendQueryParam("http://localhost:8003/#/pages/payment/result", "payNo", "PAY1"));
        assertEquals("http://localhost:8003/#/pages/payment/result?x=1&payNo=PAY1",
                PaymentSupport.appendQueryParam("http://localhost:8003/#/pages/payment/result?x=1", "payNo", "PAY1"));
    }

    @Test
    void helpersShouldNormalizeTextAndFormValues() {
        assertEquals("boom", PaymentSupport.safeMessage(new IllegalStateException("boom")));
        assertEquals("IllegalStateException", PaymentSupport.safeMessage(new IllegalStateException()));
        assertNull(PaymentSupport.trimToNull("   "));
        assertEquals("abc", PaymentSupport.trimToNull(" abc "));
        assertEquals("notify-1", PaymentSupport.bestEffortFormValue(
                "out_trade_no=PAY1&notify_id=notify-1", "notify_id"));
        assertNull(PaymentSupport.bestEffortFormValue("out_trade_no=PAY1", "notify_id"));
        assertNull(PaymentSupport.bestEffortFormValue("bad=1&notify_id=%E0%A4%A", "notify_id"));
    }
}
