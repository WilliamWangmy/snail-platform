package com.snail.platform.function.payment.job;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.service.PaymentCloseService;
import com.snail.platform.function.payment.support.PaymentConstants;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 职责:30 分钟超时关闭调度——定时扫描到期待支付单(批量 100,按到期时间升序),逐单走统一关闭流程
 * (先逐渠道查单/关单、失败保持待支付下轮重试);异常只 warn 不影响其他订单。
 */
@Component
public class PaymentTimeoutCloseJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentTimeoutCloseJob.class);

    private final PayOrderMapper orderMapper;
    private final PaymentCloseService closeService;
    private final SnailPaymentProperties properties;

    /** 注入订单读取、关闭服务与支付配置。 */
    public PaymentTimeoutCloseJob(PayOrderMapper orderMapper, PaymentCloseService closeService,
                                  SnailPaymentProperties properties) {
        this.orderMapper = orderMapper;
        this.closeService = closeService;
        this.properties = properties;
    }

    /** 固定延迟触发:扫描到期待支付单并关闭 */
    @Scheduled(fixedDelayString = "${snail.payment.timeout-scan-delay-ms:60000}")
    public void scanAndClose() {
        LocalDateTime now = LocalDateTime.now();
        List<PayOrder> orders;
        try {
            orders = TenantContextHolder.withoutTenant(() -> orderMapper.selectList(
                    Wrappers.<PayOrder>lambdaQuery()
                            .select(PayOrder::getId, PayOrder::getPayNo, PayOrder::getTenantId)
                            .eq(PayOrder::getStatus, PaymentConstants.ORDER_STATUS_PENDING)
                            .le(PayOrder::getExpireTime, now)
                            .orderByAsc(PayOrder::getExpireTime)
                            .last("LIMIT " + properties.getTimeoutScanBatch())));
        } catch (Exception e) {
            log.warn("超时关闭扫描失败: {}", e.getMessage());
            return;
        }
        for (PayOrder order : orders) {
            try {
                closeService.closeByTimeout(order.getPayNo());
            } catch (Exception e) {
                log.warn("超时关闭处理异常 payNo={}: {}", order.getPayNo(), e.getMessage());
            }
        }
    }
}
