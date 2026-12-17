package com.snail.platform.function.payment.controller;

import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.service.PaymentCallbackService;
import com.snail.platform.function.payment.support.PaymentCallbackExecutor;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentSupport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职责:支付异步回调入口(支付宝 form / 微信 JSON),位于白名单精确前缀 /system/payment/callback/**;
 * 只做原始请求读取与有界线程池提交/超时等待,业务解析与状态更新全部委托 PaymentCallbackService。
 * 应答:支付宝纯文本 success/failure;微信成功 204 无体,失败 4xx/5xx + {"code":"FAIL","message":...}。
 */
@Tag(name = "支付回调")
@RestController
@RequestMapping("/system/payment/callback")
public class PaymentCallbackController {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackController.class);

    private final PaymentCallbackService callbackService;
    private final PaymentCallbackExecutor callbackExecutor;
    private final SnailPaymentProperties properties;

    /** 注入回调服务、有界执行器与支付配置。 */
    public PaymentCallbackController(PaymentCallbackService callbackService,
                                     PaymentCallbackExecutor callbackExecutor,
                                     SnailPaymentProperties properties) {
        this.callbackService = callbackService;
        this.callbackExecutor = callbackExecutor;
        this.properties = properties;
    }

    /**
     * 支付宝异步通知:校验通过返回纯文本 success,否则 failure。
     *
     * @param request 原始请求(过滤器已包装可重复读取 body)
     * @return 纯文本应答
     */
    @PreAuthorize("permitAll()")
    @Operation(summary = "支付宝异步回调")
    @PostMapping(value = "/alipay", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> alipay(HttpServletRequest request) throws IOException {
        String rawBody = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> params = parseForm(rawBody);
        String payNo = PaymentSupport.trimToNull(params.get("out_trade_no"));
        String notifyId = PaymentSupport.trimToNull(params.get("notify_id"));
        try {
            PaymentCallbackService.CallbackResult result = callbackExecutor.execute(
                    () -> callbackService.processAlipay(params));
            return ResponseEntity.ok(result.success() ? "success" : "failure");
        } catch (TimeoutException e) {
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_ALIPAY, payNo, notifyId,
                    PaymentConstants.RESULT_TIMEOUT, "回调处理超时");
            return ResponseEntity.ok("failure");
        } catch (RejectedExecutionException e) {
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_ALIPAY, payNo, notifyId,
                    PaymentConstants.RESULT_QUEUE_FULL, "回调处理队列已满");
            return ResponseEntity.ok("failure");
        } catch (Exception e) {
            log.warn("支付宝回调入口异常 payNo={}: {}", payNo, PaymentSupport.safeMessage(e));
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_ALIPAY, payNo, notifyId,
                    PaymentConstants.RESULT_FAILED, "回调入口异常");
            return ResponseEntity.ok("failure");
        }
    }

    /**
     * 微信支付异步通知:成功 204 无响应体,失败 4xx/5xx + {"code":"FAIL","message":...}。
     *
     * @param request 原始请求(过滤器已包装可重复读取 body)
     * @return 渠道要求格式应答
     */
    @PreAuthorize("permitAll()")
    @Operation(summary = "微信支付异步回调")
    @PostMapping(value = "/wechat")
    public ResponseEntity<Map<String, String>> wechat(HttpServletRequest request) throws IOException {
        String rawBody = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> headers = headersOf(request);
        String externalNotifyId = PaymentCallbackService.bestEffortWechatNotifyId(rawBody);
        // 微信回调时间戳新鲜度校验(±timestamp-skew-seconds),过期直接失败格式应答
        long timestamp;
        try {
            timestamp = Long.parseLong(String.valueOf(headers.get("wechatpay-timestamp")).trim());
        } catch (Exception e) {
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId,
                    PaymentConstants.RESULT_BAD_REQUEST, "微信回调时间戳缺失或非法");
            return wechatFailure(HttpStatus.BAD_REQUEST, "时间戳非法");
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        if (Math.abs(nowSeconds - timestamp) > properties.getCallback().getTimestampSkewSeconds()) {
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId,
                    PaymentConstants.RESULT_BAD_REQUEST, "微信回调时间戳超出允许偏差");
            return wechatFailure(HttpStatus.BAD_REQUEST, "时间戳已过期");
        }
        try {
            PaymentCallbackService.CallbackResult result = callbackExecutor.execute(
                    () -> callbackService.processWechat(rawBody, headers));
            if (result.success()) {
                return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
            }
            return wechatFailure(HttpStatus.INTERNAL_SERVER_ERROR, result.message());
        } catch (TimeoutException e) {
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId,
                    PaymentConstants.RESULT_TIMEOUT, "回调处理超时");
            return wechatFailure(HttpStatus.SERVICE_UNAVAILABLE, "处理超时，请稍后重试");
        } catch (RejectedExecutionException e) {
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId,
                    PaymentConstants.RESULT_QUEUE_FULL, "回调处理队列已满");
            return wechatFailure(HttpStatus.SERVICE_UNAVAILABLE, "系统繁忙，请稍后重试");
        } catch (Exception e) {
            log.warn("微信回调入口异常: {}", PaymentSupport.safeMessage(e));
            callbackService.recordUnprocessed(PaymentConstants.CHANNEL_WECHAT, null, externalNotifyId,
                    PaymentConstants.RESULT_FAILED, "回调入口异常");
            return wechatFailure(HttpStatus.INTERNAL_SERVER_ERROR, "处理失败，请稍后重试");
        }
    }

    /** 微信失败应答体 {"code":"FAIL","message":...} */
    private static ResponseEntity<Map<String, String>> wechatFailure(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("code", "FAIL", "message", message == null ? "FAIL" : message));
    }

    /** 解析 application/x-www-form-urlencoded 原始 body 为参数表(URL 解码一次) */
    static Map<String, String> parseForm(String rawBody) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawBody == null || rawBody.isBlank()) {
            return params;
        }
        for (String pair : rawBody.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                key = URLDecoder.decode(key, StandardCharsets.UTF_8);
                value = URLDecoder.decode(value, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                // 非法编码保留原值,由后续验签/校验拒绝
            }
            params.put(key, value);
        }
        return params;
    }

    /** 提取请求头并统一转为小写键 */
    private static Map<String, String> headersOf(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        Enumeration<String> names = request.getHeaderNames();
        if (names != null) {
            while (names.hasMoreElements()) {
                String name = names.nextElement();
                headers.put(name.toLowerCase(java.util.Locale.ROOT), request.getHeader(name));
            }
        }
        return headers;
    }
}
