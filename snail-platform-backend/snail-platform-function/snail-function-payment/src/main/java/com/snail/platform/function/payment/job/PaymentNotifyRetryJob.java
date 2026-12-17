package com.snail.platform.function.payment.job;

import com.snail.platform.function.payment.service.PaymentNotifyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 职责:支付成功通知补偿调度——每分钟扫描待发送/失败待重试的已支付订单,
 * 逐单加锁重试并由 existsByBiz 防重;通知失败不影响支付状态。
 */
@Component
public class PaymentNotifyRetryJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentNotifyRetryJob.class);

    private final PaymentNotifyService notifyService;

    /** 注入通知服务。 */
    public PaymentNotifyRetryJob(PaymentNotifyService notifyService) {
        this.notifyService = notifyService;
    }

    /** 固定延迟触发:补偿发送支付成功站内通知 */
    @Scheduled(fixedDelayString = "${snail.payment.notify-retry-delay-ms:60000}")
    public void retry() {
        try {
            notifyService.retryPendingNotifications();
        } catch (Exception e) {
            log.warn("通知补偿任务异常: {}", e.getMessage());
        }
    }
}
