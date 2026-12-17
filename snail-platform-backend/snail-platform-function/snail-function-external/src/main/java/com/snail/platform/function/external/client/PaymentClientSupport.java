package com.snail.platform.function.external.client;

import cn.hutool.core.util.StrUtil;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 职责:支付渠道客户端共用的小工具——标题清理/截断与 URL 编码,避免支付宝/微信客户端重复实现。
 * 口径:标题去控制字符、空白兜底为"订单支付"并按渠道长度上限截断。
 */
final class PaymentClientSupport {

    private PaymentClientSupport() {
    }

    /**
     * 清洗订单标题:去除控制字符、trim,空标题兜底,超长截断。
     *
     * @param title     原始标题,可空
     * @param maxLength 渠道允许的最大长度
     * @return 可安全放入渠道请求的标题
     */
    static String sanitizeTitle(String title, int maxLength) {
        String cleaned = title == null ? "" : title.replaceAll("[\\p{Cntrl}]", "").trim();
        if (cleaned.isEmpty()) {
            cleaned = "订单支付";
        }
        return cleaned.length() > maxLength ? cleaned.substring(0, maxLength) : cleaned;
    }

    /**
     * UTF-8 URL 编码,空值按空串处理。
     *
     * @param value 原值,可空
     * @return 编码后字符串
     */
    static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    /**
     * 判空后返回传入值,空白即抛 IllegalArgumentException(由调用方按渠道异常包装)。
     *
     * @param value   待校验值
     * @param message 缺失提示
     * @return 非空白原值
     */
    static String requireText(String value, String message) {
        if (StrUtil.isBlank(value)) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }
}
