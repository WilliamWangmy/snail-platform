package com.snail.platform.function.payment.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.service.PaymentCallbackService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 职责:回调入口防护过滤器单测——路径矩阵参数/编码归一、未知渠道拒绝、内容类型拒绝留痕与原子限流脚本。
 */
class PaymentCallbackGuardFilterTest {

    private SnailPaymentProperties properties;
    private StringRedisTemplate redisTemplate;
    private PaymentCallbackService callbackService;
    private PaymentCallbackGuardFilter filter;

    @BeforeEach
    void setUp() {
        properties = new SnailPaymentProperties();
        properties.getCallback().setRateLimitPerSecond(2);
        redisTemplate = mock(StringRedisTemplate.class);
        callbackService = mock(PaymentCallbackService.class);
        filter = new PaymentCallbackGuardFilter(properties, redisTemplate, callbackService);
    }

    private MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setContextPath("");
        return request;
    }

    @Test
    void normalizePathShouldStripMatrixParamsTrailingSlashAndDecode() {
        assertEquals("/system/payment/callback/alipay",
                PaymentCallbackGuardFilter.normalizeCallbackPath(
                        request("/system/payment/callback/alipay;foo=bar")));
        assertEquals("/system/payment/callback/wechat",
                PaymentCallbackGuardFilter.normalizeCallbackPath(
                        request("/system/payment/callback//wechat/")));
        assertEquals("/system/payment/callback/wechat",
                PaymentCallbackGuardFilter.normalizeCallbackPath(
                        request("/system/payment/callback/%77echat;x=1")));
        MockHttpServletRequest contextRequest = request("/context/system/payment/callback/alipay");
        contextRequest.setContextPath("/context");
        assertEquals("/system/payment/callback/alipay",
                PaymentCallbackGuardFilter.normalizeCallbackPath(contextRequest));
    }

    @Test
    void shouldNotFilterShouldKeepCallbackPrefixedPathsInGuard() {
        assertFalse(filter.shouldNotFilter(request("/system/payment/callback/alipay;foo")));
        assertFalse(filter.shouldNotFilter(request("/system/payment/callback/wechat/")));
        assertFalse(filter.shouldNotFilter(request("/system/payment/callback/unknown")));
        assertTrue(filter.shouldNotFilter(request("/system/other")));
    }

    @Test
    void unknownChannelShouldBeRejectedWithoutInvokingChain() throws Exception {
        MockHttpServletRequest request = request("/system/payment/callback/alipay;foo/bar");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertEquals(404, response.getStatus());
        verify(callbackService, never()).recordUnprocessed(anyString(), any(), any(), anyString(), anyString());
    }

    @Test
    void invalidContentTypeShouldRecordWechatExternalNotifyId() throws Exception {
        MockHttpServletRequest request = request("/system/payment/callback/wechat");
        request.setContentType("text/plain");
        request.setContent("{\"id\":\"wx-1\"}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        assertEquals(400, response.getStatus());
        verify(callbackService).recordUnprocessed("WECHAT", null, "wx-1",
                PaymentConstants.RESULT_BAD_REQUEST, "Content-Type 不正确");
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void rateLimitShouldUseAtomicScriptAndRejectOverLimit() {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L, 2L, 3L);
        assertTrue(filter.allowByRateLimit("alipay"));
        assertTrue(filter.allowByRateLimit("alipay"));
        assertFalse(filter.allowByRateLimit("alipay"));
        ArgumentCaptor<RedisScript<Long>> scriptCaptor = ArgumentCaptor.forClass(RedisScript.class);
        ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
        verify(redisTemplate, times(3)).execute(scriptCaptor.capture(), keysCaptor.capture(),
                org.mockito.ArgumentMatchers.eq("2000"));
        String script = scriptCaptor.getValue().getScriptAsString();
        assertTrue(script.contains("'incr'"));
        assertTrue(script.contains("'pexpire'"));
        assertTrue(keysCaptor.getValue().get(0).startsWith("snail:payment:callback:rate:alipay:"));
    }

    @Test
    void rateLimitRejectionShouldPreserveWechatExternalNotifyId() throws Exception {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any())).thenReturn(3L);
        MockHttpServletRequest request = request("/system/payment/callback/wechat");
        request.setContentType("application/json");
        request.setContent("{\"id\":\"wx-rate-1\"}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        assertEquals(503, response.getStatus());
        verify(callbackService).recordUnprocessed("WECHAT", null, "wx-rate-1",
                PaymentConstants.RESULT_RATE_LIMITED, "回调请求过于频繁");
    }

    @Test
    void rateLimitShouldFailOpenWhenRedisUnavailable() {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new IllegalStateException("redis down"));
        assertTrue(filter.allowByRateLimit("wechat"));
    }
}
