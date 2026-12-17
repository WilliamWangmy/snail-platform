package com.snail.platform.function.external.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ChannelNotification;
import com.snail.platform.function.external.api.ChannelNotifyRequest;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.config.SnailExternalProperties;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 职责:支付宝客户端纯协议逻辑单测——RSA2 签名验签、待签名串排序、响应节点原文截取、
 * 金额换算与异步通知验签解析,不发起网络调用。
 */
class AlipayClientTest {

    private static String privateKeyBase64;
    private static String publicKeyBase64;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        privateKeyBase64 = Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded());
        publicKeyBase64 = Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    @Test
    void signContentShouldSortFilterAndExcludeKeys() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("sign", "should-ignore");
        params.put("sign_type", "RSA2");
        params.put("method", "alipay.trade.query");
        params.put("app_id", "2021000001");
        params.put("empty", "  ");
        String content = AlipayClient.signContentWithout(params, "sign", "sign_type");
        assertEquals("app_id=2021000001&method=alipay.trade.query", content);
    }

    @Test
    void rsa2SignAndVerifyRoundTrip() {
        String content = "app_id=2021000001&biz_content={\"out_trade_no\":\"PAY1\"}&method=alipay.trade.query";
        String sign = AlipayClient.signRsa2(content, privateKeyBase64);
        assertTrue(AlipayClient.verifyRsa2(content, sign, publicKeyBase64));
        assertFalse(AlipayClient.verifyRsa2(content + "tampered", sign, publicKeyBase64));
    }

    @Test
    void extractJsonObjectShouldReturnExactRawSubstring() {
        String body = "{\"alipay_trade_query_response\":{\"code\":\"10000\",\"msg\":\"Success\","
                + "\"nested\":{\"x\":\"}\\\"y\"}},\"sign\":\"abc\"}";
        String node = AlipayClient.extractJsonObject(body, "alipay_trade_query_response");
        assertNotNull(node);
        assertEquals("{\"code\":\"10000\",\"msg\":\"Success\",\"nested\":{\"x\":\"}\\\"y\"}}", node);
        assertNull(AlipayClient.extractJsonObject(body, "not_exists"));
    }

    @Test
    void amountAndTitleHelpers() {
        assertEquals("12.34", AlipayClient.formatYuan(1234));
        assertEquals(1234L, AlipayClient.parseAmountFen("12.34"));
        assertNull(AlipayClient.parseAmountFen("bad"));
        assertEquals("订单支付", AlipayClient.sanitizeTitle("  ", 256));
        assertEquals("ab", AlipayClient.sanitizeTitle("ab\u0000cd", 2));
    }

    @Test
    void parseNotificationShouldVerifyAndMapFields() {
        AlipayClient client = new AlipayClient(null, new SnailExternalProperties());
        Map<String, String> params = new LinkedHashMap<>();
        params.put("notify_id", "notify-001");
        params.put("out_trade_no", "PAY20261216000000001");
        params.put("trade_no", "2026121622001");
        params.put("total_amount", "12.34");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("app_id", "2021000001");
        params.put("gmt_payment", "2026-12-16 10:20:30");
        params.put("sign_type", "RSA2");
        String content = AlipayClient.signContentWithout(params, "sign", "sign_type");
        params.put("sign", AlipayClient.signRsa2(content, privateKeyBase64));
        ChannelCredential credential = new ChannelCredential("ALIPAY", "SANDBOX", "2021000001",
                null, null, null, null, null, null, publicKeyBase64, null, null);

        ChannelNotification notification = client.parseNotification(
                ChannelNotifyRequest.alipay(params, credential));
        assertEquals("PAY20261216000000001", notification.payNo());
        assertEquals("2026121622001", notification.channelTradeNo());
        assertEquals(1234L, notification.amountFen());
        assertEquals("CNY", notification.currency());
        assertEquals("notify-001", notification.notifyId());
        assertEquals("notify-001", notification.externalNotifyId());
        assertTrue(notification.success());
        assertEquals(LocalDateTime.of(2026, 12, 16, 10, 20, 30), notification.paidTime());
        assertEquals("2021000001", notification.appId());
    }

    @Test
    void parseNotificationShouldRejectMissingNotifyId() {
        AlipayClient client = new AlipayClient(null, new SnailExternalProperties());
        Map<String, String> params = new LinkedHashMap<>();
        params.put("out_trade_no", "PAY2");
        params.put("total_amount", "1.00");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("app_id", "2021000001");
        params.put("sign_type", "RSA2");
        String content = AlipayClient.signContentWithout(params, "sign", "sign_type");
        params.put("sign", AlipayClient.signRsa2(content, privateKeyBase64));
        ChannelCredential credential = new ChannelCredential("ALIPAY", "SANDBOX", "2021000001",
                null, null, null, null, null, null, publicKeyBase64, null, null);
        ExternalCallException error = assertThrows(ExternalCallException.class,
                () -> client.parseNotification(ChannelNotifyRequest.alipay(params, credential)));
        assertTrue(error.getMessage().contains("notify_id"));
    }

    @Test
    void gatewayUrlShouldRejectUnknownOrNonCanonicalEnvironment() {
        assertEquals(AlipayClient.PROD_GATEWAY, AlipayClient.gatewayUrl("PROD"));
        assertEquals(AlipayClient.SANDBOX_GATEWAY, AlipayClient.gatewayUrl("SANDBOX"));
        assertThrows(ExternalCallException.class, () -> AlipayClient.gatewayUrl("prod"));
        assertThrows(ExternalCallException.class, () -> AlipayClient.gatewayUrl(" SANDBOX "));
        assertThrows(ExternalCallException.class, () -> AlipayClient.gatewayUrl("TEST"));
    }
}
