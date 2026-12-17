package com.snail.platform.function.payment.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 职责:支付域配置单点——主密钥、回调基址、H5 回跳地址、超时/调度批量/通知补偿与回调防护参数。
 * 上游:application*.yml 与 config/payment.yml 的 snail.payment 段;下游:payment 各服务/过滤器/调度任务。
 * 口径:主密钥与生产地址由环境变量注入,启动时由 PaymentSecretCipher / PaymentStartupValidator 校验。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "snail.payment")
public class SnailPaymentProperties {

    /** 主密钥 Base64 32 字节,渠道配置密文字段加解密用 */
    private String secretKey;

    /** 渠道回调公网基址,拼 /api/system/payment/callback/{channel} */
    private String callbackBaseUrl;

    /** H5 支付结果/回跳页面基址,拼 ?payNo= */
    private String h5ReturnUrl;

    /** 支付单超时分钟数,默认 30 */
    private int orderTimeoutMinutes = 30;

    /** 超时关闭扫描间隔毫秒,默认 60000 */
    private long timeoutScanDelayMs = 60000;

    /** 超时关闭单批数量,默认 100 */
    private int timeoutScanBatch = 100;

    /** 主动查单扫描间隔毫秒,默认 120000 */
    private long activeQueryDelayMs = 120000;

    /** 主动查单最小订单年龄分钟数,默认 5 */
    private int activeQueryMinAgeMinutes = 5;

    /** 主动查单同渠道尝试间隔分钟数,默认 5 */
    private int activeQueryIntervalMinutes = 5;

    /** 主动查单单批行数,默认 100 */
    private int activeQueryBatch = 100;

    /** 通知补偿扫描间隔毫秒,默认 60000 */
    private long notifyRetryDelayMs = 60000;

    /** 通知补偿单批数量,默认 100 */
    private int notifyRetryBatch = 100;

    /** 回调入口防护配置 */
    private final Callback callback = new Callback();

    /** 回调防护参数:体积上限、超时、线程池、时间戳窗口与限流阈值 */
    @Getter
    @Setter
    public static class Callback {

        /** 回调请求体/表单参数总大小上限(字节),默认 65536 */
        private int maxBodyBytes = 65536;

        /** 回调业务有界线程池等待上限(毫秒),默认 4500 */
        private long timeoutMs = 4500;

        /** 回调业务线程池工作线程数,默认 8 */
        private int workerThreads = 8;

        /** 回调业务线程池队列容量,默认 200 */
        private int queueCapacity = 200;

        /** 微信回调时间戳偏差上限(秒),默认 300 */
        private int timestampSkewSeconds = 300;

        /** 应用层按渠道每秒限流阈值,默认 50 */
        private int rateLimitPerSecond = 50;
    }
}
