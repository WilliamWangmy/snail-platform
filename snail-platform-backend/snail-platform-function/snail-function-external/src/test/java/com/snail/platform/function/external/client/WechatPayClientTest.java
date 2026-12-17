package com.snail.platform.function.external.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/**
 * 职责:微信支付客户端纯时间换算单测——RFC3339 东八区时间解析为本地时间。
 */
class WechatPayClientTest {

    @Test
    void parseWechatTimeShouldConvertToChinaLocal() {
        assertEquals(LocalDateTime.of(2026, 12, 16, 10, 20, 30),
                WechatPayClient.parseWechatTime("2026-12-16T10:20:30+08:00"));
        assertEquals(LocalDateTime.of(2026, 12, 16, 10, 20, 30),
                WechatPayClient.parseWechatTime("2026-12-16T02:20:30Z"));
        assertNull(WechatPayClient.parseWechatTime(""));
        assertNull(WechatPayClient.parseWechatTime("not-a-time"));
    }
}
