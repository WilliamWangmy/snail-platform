package com.snail.platform.function.payment.support;

import com.snail.platform.function.payment.config.SnailPaymentProperties;
import java.util.Arrays;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 职责:支付配置启动期校验——回调基址/H5 回跳地址/超时/批量/线程池参数合法性,
 * 生产 profile 强制 HTTPS 且回调基址不带尾斜杠;不合法直接拒绝启动。
 * 上游:SnailPaymentProperties;下游:支付回调 URL 拼接与各服务参数消费。
 */
@Component
public class PaymentStartupValidator {

    /** 生产 profile 标识 */
    private static final String PROD_PROFILE = "prod";

    /** 启动期校验支付配置并失败即拒绝启动。 */
    public PaymentStartupValidator(SnailPaymentProperties properties, Environment environment) {
        boolean prod = Arrays.asList(environment.getActiveProfiles()).contains(PROD_PROFILE);
        validateUrls(properties, prod);
        validateNumbers(properties);
    }

    /** 校验回调基址与 H5 回跳地址 */
    private static void validateUrls(SnailPaymentProperties properties, boolean prod) {
        String callback = properties.getCallbackBaseUrl();
        if (callback == null || callback.isBlank()) {
            throw new IllegalStateException("snail.payment.callback-base-url 未配置,拒绝启动");
        }
        if (!callback.startsWith("http://") && !callback.startsWith("https://")) {
            throw new IllegalStateException("snail.payment.callback-base-url 必须是绝对 URL");
        }
        if (callback.endsWith("/")) {
            throw new IllegalStateException("snail.payment.callback-base-url 不能以 / 结尾");
        }
        if (prod && !callback.startsWith("https://")) {
            throw new IllegalStateException("生产环境 snail.payment.callback-base-url 必须使用 HTTPS");
        }
        String h5 = properties.getH5ReturnUrl();
        if (h5 == null || h5.isBlank()) {
            throw new IllegalStateException("snail.payment.h5-return-url 未配置,拒绝启动");
        }
        if (prod && !h5.startsWith("https://")) {
            throw new IllegalStateException("生产环境 snail.payment.h5-return-url 必须使用 HTTPS");
        }
    }

    /** 校验数值参数正数约束 */
    private static void validateNumbers(SnailPaymentProperties properties) {
        if (properties.getOrderTimeoutMinutes() <= 0) {
            throw new IllegalStateException("snail.payment.order-timeout-minutes 必须大于 0");
        }
        if (properties.getTimeoutScanDelayMs() <= 0 || properties.getTimeoutScanBatch() <= 0
                || properties.getActiveQueryDelayMs() <= 0 || properties.getActiveQueryMinAgeMinutes() <= 0
                || properties.getActiveQueryIntervalMinutes() <= 0 || properties.getActiveQueryBatch() <= 0
                || properties.getNotifyRetryDelayMs() <= 0 || properties.getNotifyRetryBatch() <= 0) {
            throw new IllegalStateException("snail.payment 调度与批量配置必须大于 0");
        }
        SnailPaymentProperties.Callback callback = properties.getCallback();
        if (callback.getMaxBodyBytes() <= 0 || callback.getTimeoutMs() <= 0
                || callback.getWorkerThreads() <= 0 || callback.getQueueCapacity() <= 0
                || callback.getTimestampSkewSeconds() <= 0 || callback.getRateLimitPerSecond() <= 0) {
            throw new IllegalStateException("snail.payment.callback 防护配置必须大于 0");
        }
    }
}
