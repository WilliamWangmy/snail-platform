package com.snail.platform.function.payment.service;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.function.external.api.ChannelNotification;
import com.snail.platform.function.external.api.ChannelNotifyRequest;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.payment.entity.PayChannelRecord;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.mapper.PayChannelRecordMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentSupport;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 职责:支付异步回调处理服务——验签解密 → 订单/金额/币种/appid/商户号业务校验 → 仅成功记录去重 →
 * 调用 PaymentStateService CAS 跃迁 → 提交后触发一次通知;负责失败/超时/限流等摘要留痕。
 * 口径:4.5 秒超时后后台任务可继续完成,状态 CAS 与成功记录唯一键收敛单一结果与一次通知。
 * 上游:PaymentCallbackController 有界线程池;下游:渠道端口、状态服务、通知服务、渠道记录。
 */
@Service
public class PaymentCallbackService {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackService.class);

    private final PayOrderMapper orderMapper;
    private final PayChannelRecordMapper recordMapper;
    private final PaymentChannelConfigService configService;
    private final PaymentChannelClientFacade channelClient;
    private final PaymentStateService stateService;
    private final PaymentNotifyService notifyService;

    /** 注入回调处理所需依赖。 */
    public PaymentCallbackService(PayOrderMapper orderMapper, PayChannelRecordMapper recordMapper,
                                  PaymentChannelConfigService configService,
                                  PaymentChannelClientFacade channelClient, PaymentStateService stateService,
                                  PaymentNotifyService notifyService) {
        this.orderMapper = orderMapper;
        this.recordMapper = recordMapper;
        this.configService = configService;
        this.channelClient = channelClient;
        this.stateService = stateService;
        this.notifyService = notifyService;
    }

    /** 回调处理结果 */
    public record CallbackResult(
            boolean success, // 处理是否成功(渠道应答 success/204)
            String message) { // 失败原因摘要,成功为 success

        /** 构造成功结果 */
        public static CallbackResult ok() {
            return new CallbackResult(true, "success");
        }

        /**
         * 构造失败结果。
         *
         * @param message 失败原因摘要
         * @return 失败结果
         */
        public static CallbackResult fail(String message) {
            return new CallbackResult(false, message);
        }
    }

    /**
     * 处理支付宝异步通知(在回调线程池中执行)。
     *
     * @param formParams 请求原始 body 解析出的表单参数(已 URL 解码)
     * @return 处理结果(true 返回渠道 success,false 返回 failure)
     */
    public CallbackResult processAlipay(Map<String, String> formParams) {
        String payNo = PaymentSupport.trimToNull(formParams.get("out_trade_no"));
        String externalNotifyId = PaymentSupport.trimToNull(formParams.get("notify_id"));
        try {
            ChannelCredential credential;
            try {
                credential = configService.requireCredential(PaymentConstants.CHANNEL_ALIPAY);
            } catch (Exception e) {
                recordUnprocessed(PaymentConstants.CHANNEL_ALIPAY, payNo, externalNotifyId,
                        PaymentConstants.RESULT_FAILED, "支付宝渠道配置不可用");
                return CallbackResult.fail("配置不可用");
            }
            ChannelNotification notification;
            try {
                notification = channelClient.port(PaymentConstants.CHANNEL_ALIPAY)
                        .parseNotification(ChannelNotifyRequest.alipay(formParams, credential));
            } catch (ExternalCallException e) {
                String result = callbackFailureResult(e);
                recordUnprocessed(PaymentConstants.CHANNEL_ALIPAY, payNo, externalNotifyId, result,
                        "支付宝通知校验/解析失败");
                log.warn("支付宝回调处理失败 result={} payNo={}: {}", result, payNo, e.getMessage());
                return CallbackResult.fail("回调校验失败");
            }
            return applyNotification(notification, credential);
        } catch (Exception e) {
            log.warn("支付宝回调处理异常 payNo={}: {}", payNo, PaymentSupport.safeMessage(e));
            recordUnprocessed(PaymentConstants.CHANNEL_ALIPAY, payNo, externalNotifyId,
                    PaymentConstants.RESULT_FAILED, "回调处理异常");
            return CallbackResult.fail("处理异常");
        }
    }

    /**
     * 处理微信支付异步通知(在回调线程池中执行,原始 body 不重序列化)。
     *
     * @param rawBody 原始请求体
     * @param headers 请求头(键小写)
     * @return 处理结果
     */
    public CallbackResult processWechat(String rawBody, Map<String, String> headers) {
        String externalNotifyId = bestEffortWechatNotifyId(rawBody);
        try {
            ChannelCredential credential;
            try {
                credential = configService.requireCredential(PaymentConstants.CHANNEL_WECHAT);
            } catch (Exception e) {
                recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId,
                        PaymentConstants.RESULT_FAILED, "微信渠道配置不可用");
                return CallbackResult.fail("配置不可用");
            }
            ChannelNotification notification;
            try {
                notification = channelClient.port(PaymentConstants.CHANNEL_WECHAT)
                        .parseNotification(ChannelNotifyRequest.wechat(rawBody, headers, credential));
            } catch (ExternalCallException e) {
                String result = callbackFailureResult(e);
                recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId, result,
                        "微信通知校验/解析失败");
                log.warn("微信回调处理失败 result={}: {}", result, e.getMessage());
                return CallbackResult.fail("回调校验失败");
            }
            return applyNotification(notification, credential);
        } catch (Exception e) {
            log.warn("微信回调处理异常: {}", PaymentSupport.safeMessage(e));
            recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId,
                    PaymentConstants.RESULT_FAILED, "回调处理异常");
            return CallbackResult.fail("处理异常");
        }
    }

    /**
     * 入口防护/超时/队列满等未进入业务解析的失败留痕(notify_id 置 NULL)。
     *
     * @param channelCode      渠道代码
     * @param payNo            支付单号,未知可空
     * @param externalNotifyId 原始通知 ID,未知可空
     * @param processResult    处理结果码
     * @param errorMessage     错误摘要
     */
    public void recordUnprocessed(String channelCode, String payNo, String externalNotifyId,
                                  String processResult, String errorMessage) {
        try {
            stateService.recordResult(null, payNo, channelCode, PaymentConstants.RECORD_NOTIFY,
                    processResult, externalNotifyId, null, null, errorMessage, null, null, null);
        } catch (Exception e) {
            log.warn("支付回调失败记录落库失败 channel={} result={}: {}", channelCode, processResult, e.getMessage());
        }
    }

    /** 通知业务校验与状态应用(订单找到后切入归属租户上下文) */
    private CallbackResult applyNotification(ChannelNotification notification, ChannelCredential credential) {
        String payNo = notification.payNo();
        PayOrder probe = TenantContextHolder.withoutTenant(() -> orderMapper.selectOne(
                Wrappers.<PayOrder>lambdaQuery().eq(PayOrder::getPayNo, payNo)));
        if (probe == null) {
            recordUnprocessed(notification.channelCode(), payNo, notification.externalNotifyId(),
                    PaymentConstants.RESULT_ORDER_NOT_FOUND, "订单不存在");
            log.warn("支付回调订单不存在 payNo={} channel={}", payNo, notification.channelCode());
            return CallbackResult.fail("订单不存在");
        }
        Long tenantId = probe.getTenantId();
        return TenantContextHolder.asTenant(tenantId, () -> applyInTenant(probe, notification, credential));
    }

    /** 商户内业务校验 + 成功记录去重 + CAS 状态跃迁 + 提交后通知 */
    private CallbackResult applyInTenant(PayOrder probe, ChannelNotification notification,
                                         ChannelCredential credential) {
        PayOrder order = orderMapper.selectOne(Wrappers.<PayOrder>lambdaQuery()
                .eq(PayOrder::getPayNo, notification.payNo()));
        if (order == null) {
            recordUnprocessed(notification.channelCode(), notification.payNo(), notification.externalNotifyId(),
                    PaymentConstants.RESULT_ORDER_NOT_FOUND, "订单不存在");
            return CallbackResult.fail("订单不存在");
        }
        String businessError = validateBusiness(order, notification, credential);
        if (businessError != null) {
            stateService.recordResult(order, null, notification.channelCode(), PaymentConstants.RECORD_NOTIFY,
                    PaymentConstants.RESULT_BUSINESS_FAILED, notification.externalNotifyId(),
                    notification.channelTradeNo(), notification.rawStatus(), businessError, null, null,
                    order.getTenantId());
            log.warn("支付回调业务校验失败 payNo={} channel={}: {}", order.getPayNo(),
                    notification.channelCode(), businessError);
            return CallbackResult.fail(businessError);
        }
        if (!notification.success()) {
            // 非成功交易状态/事件:已接收但不改状态
            stateService.recordResult(order, null, notification.channelCode(), PaymentConstants.RECORD_NOTIFY,
                    PaymentConstants.RESULT_IGNORED, notification.externalNotifyId(),
                    notification.channelTradeNo(), notification.rawStatus(), null, null, null,
                    order.getTenantId());
            return CallbackResult.ok();
        }
        Long duplicates = recordMapper.selectCount(Wrappers.<PayChannelRecord>lambdaQuery()
                .eq(PayChannelRecord::getChannelCode, notification.channelCode())
                .eq(PayChannelRecord::getNotifyId, notification.notifyId())
                .eq(PayChannelRecord::getProcessResult, PaymentConstants.RESULT_SUCCESS));
        if (duplicates != null && duplicates > 0) {
            return CallbackResult.ok();
        }
        try {
            boolean transitioned = stateService.applyPaid(order, notification.channelCode(),
                    notification.channelTradeNo(), notification.paidTime(), PaymentConstants.RECORD_NOTIFY,
                    notification.rawStatus(), notification.notifyId(), notification.externalNotifyId());
            if (transitioned) {
                notifyService.sendPendingNotification(order.getId(), order.getTenantId());
            }
            return CallbackResult.ok();
        } catch (DuplicateKeyException e) {
            // 并发重复成功回调:成功记录唯一键冲突,按已成功幂等返回
            return CallbackResult.ok();
        } catch (Exception e) {
            log.warn("支付回调状态应用异常 payNo={} channel={}: {}", order.getPayNo(),
                    notification.channelCode(), PaymentSupport.safeMessage(e));
            stateService.recordResult(order, null, notification.channelCode(), PaymentConstants.RECORD_NOTIFY,
                    PaymentConstants.RESULT_FAILED, notification.externalNotifyId(),
                    notification.channelTradeNo(), notification.rawStatus(), "状态应用异常", null, null,
                    order.getTenantId());
            return CallbackResult.fail("处理失败");
        }
    }

    /** 业务校验:金额/币种/appid/商户号;返回 null 表示通过,否则返回拒绝原因 */
    private static String validateBusiness(PayOrder order, ChannelNotification n, ChannelCredential credential) {
        if (n.amountFen() == null || !n.amountFen().equals(order.getAmount())) {
            return "金额不一致";
        }
        if (!PaymentConstants.CURRENCY_CNY.equals(n.currency())) {
            return "币种不一致";
        }
        if (StrUtil.isBlank(n.appId()) || !matchesAppId(n.channelCode(), n.appId(), credential)) {
            return "appId 与渠道配置不一致";
        }
        if (StrUtil.isNotBlank(n.sellerId()) && StrUtil.isNotBlank(credential.merchantId())
                && !PaymentSupport.trimToNull(credential.merchantId()).equals(PaymentSupport.trimToNull(n.sellerId()))) {
            return "商户号与渠道配置不一致";
        }
        return null;
    }

    /** 通知 appId 是否属于当前渠道配置 */
    private static boolean matchesAppId(String channelCode, String appId, ChannelCredential credential) {
        if (PaymentConstants.CHANNEL_ALIPAY.equals(channelCode)) {
            return appId.equals(PaymentSupport.trimToNull(credential.appIdH5())) || appId.equals(PaymentSupport.trimToNull(credential.appIdApp()));
        }
        return appId.equals(PaymentSupport.trimToNull(credential.appIdH5())) || appId.equals(PaymentSupport.trimToNull(credential.appIdMiniapp()))
                || appId.equals(PaymentSupport.trimToNull(credential.appIdApp()));
    }

    /** 渠道解析异常到处理结果码映射 */
    private static String callbackFailureResult(ExternalCallException e) {
        String action = e.getAction() == null ? "" : e.getAction().toLowerCase(Locale.ROOT);
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (action.contains("sign")) {
            return PaymentConstants.RESULT_SIGN_FAILED;
        }
        if (message.contains("notify_id")) {
            return PaymentConstants.RESULT_NOTIFY_ID_MISSING;
        }
        if (message.contains("app_id") || message.contains("seller_id")) {
            return PaymentConstants.RESULT_BUSINESS_FAILED;
        }
        return PaymentConstants.RESULT_PARSE_FAILED;
    }

    /** 微信原始 body 顶层 id 尽力解析(仅供失败记录审计,不参与安全判定) */
    public static String bestEffortWechatNotifyId(String rawBody) {
        if (StrUtil.isBlank(rawBody)) {
            return null;
        }
        try {
            JSONObject outer = JSONUtil.parseObj(rawBody);
            String id = outer.getStr("id");
            return id == null || id.isBlank() ? null : PaymentSupport.trimToNull(id);
        } catch (Exception e) {
            return null;
        }
    }
}
