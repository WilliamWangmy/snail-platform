package com.snail.platform.function.payment.support;

import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.service.PaymentCallbackService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 职责:支付回调入口防护过滤器——仅拦截 /system/payment/callback/**:
 * 规范化路径(去矩阵参数/尾斜杠/编码)后校验 Content-Type、请求体/表单总大小 ≤ max-body-bytes、
 * Redis 按渠道固定窗口原子限流;通过则包装可重复读取请求体交给控制器,拒绝时按渠道失败格式直接应答并留痕。
 * 口径:微信应答 4xx/5xx + {"code":"FAIL","message":...},支付宝纯文本 failure;未知渠道直接拒绝不静默放行。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class PaymentCallbackGuardFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackGuardFilter.class);

    /** 回调路径前缀 */
    private static final String CALLBACK_PREFIX = "/system/payment/callback/";

    /** 限流键前缀 */
    private static final String RATE_KEY_PREFIX = "snail:payment:callback:rate:";

    /** 限流键 TTL(毫秒):覆盖当前秒窗口并留 1 秒余量 */
    private static final String RATE_TTL_MS = "2000";

    /** 原子限流脚本:首次计数同时设置过期时间,避免 INCR 后进程中断/异常留下永久键 */
    private static final RedisScript<Long> RATE_SCRIPT = new DefaultRedisScript<>(
            "local c = redis.call('incr', KEYS[1]) "
                    + "if c == 1 then redis.call('pexpire', KEYS[1], ARGV[1]) end "
                    + "return c",
            Long.class);

    private final SnailPaymentProperties properties;
    private final StringRedisTemplate redisTemplate;
    private final PaymentCallbackService callbackService;

    /** 注入保护器依赖:配置、Redis 与回调失败留痕服务。 */
    public PaymentCallbackGuardFilter(SnailPaymentProperties properties, StringRedisTemplate redisTemplate,
                                      PaymentCallbackService callbackService) {
        this.properties = properties;
        this.redisTemplate = redisTemplate;
        this.callbackService = callbackService;
    }

    /**
     * 仅放行非回调路径;命中回调前缀的请求一律进入防护(含矩阵参数/尾斜杠/未知渠道),不再静默跳过。
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !normalizeCallbackPath(request).startsWith(CALLBACK_PREFIX);
    }

    /** 防护主流程:规范化路径 → 渠道白名单 → 体积/内容类型/限流 → 包装请求放行 */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = normalizeCallbackPath(request);
        if (!path.startsWith(CALLBACK_PREFIX) || path.contains("..")) {
            writeUnknownChannel(response);
            return;
        }
        String channel = path.substring(CALLBACK_PREFIX.length());
        boolean alipay = "alipay".equals(channel);
        boolean wechat = "wechat".equals(channel);
        if (!alipay && !wechat) {
            writeUnknownChannel(response);
            return;
        }
        String channelCode = alipay ? PaymentConstants.CHANNEL_ALIPAY : PaymentConstants.CHANNEL_WECHAT;
        String expectedContentType = alipay ? "application/x-www-form-urlencoded" : "application/json";
        int maxBytes = properties.getCallback().getMaxBodyBytes();
        long contentLength = request.getContentLengthLong();
        if (contentLength > maxBytes) {
            reject(response, alipay, 413, PaymentConstants.RESULT_BAD_REQUEST, "请求体超过大小上限",
                    channelCode, null);
            return;
        }
        byte[] body;
        try {
            body = readLimited(request, maxBytes);
        } catch (BodyTooLargeException e) {
            reject(response, alipay, 413, PaymentConstants.RESULT_BAD_REQUEST, "请求体超过大小上限",
                    channelCode, null);
            return;
        }
        String rawBody = new String(body, StandardCharsets.UTF_8);
        String externalNotifyId = extractExternalNotifyId(alipay, rawBody);
        String contentType = request.getContentType();
        String mediaType = contentType == null ? "" : contentType.split(";")[0].trim().toLowerCase();
        if (!expectedContentType.equals(mediaType)) {
            reject(response, alipay, 400, PaymentConstants.RESULT_BAD_REQUEST, "Content-Type 不正确",
                    channelCode, externalNotifyId);
            return;
        }
        if (!allowByRateLimit(channel)) {
            reject(response, alipay, 503, PaymentConstants.RESULT_RATE_LIMITED, "回调请求过于频繁",
                    channelCode, externalNotifyId);
            return;
        }
        chain.doFilter(new CachedBodyRequest(request, body), response);
    }

    /**
     * 读取请求体并限制体积,超过上限抛 BodyTooLargeException。
     *
     * @param request  原始请求
     * @param maxBytes 允许最大字节数
     * @return 请求体字节
     * @throws IOException 读取失败
     */
    private static byte[] readLimited(HttpServletRequest request, int maxBytes) throws IOException {
        byte[] buffer = new byte[Math.min(maxBytes + 1, 8192)];
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.InputStream in = request.getInputStream();
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (out.size() > maxBytes) {
                throw new BodyTooLargeException();
            }
        }
        return out.toByteArray();
    }

    /**
     * Redis 固定窗口原子限流:每渠道每秒计数,Lua 保证首次计数与 TTL 原子设置;
     * Redis 故障时降级放行并告警(支付回调可用性优先,状态幂等与验签仍兜底)。
     *
     * @param rawChannel 渠道路径段 alipay/wechat
     * @return 放行返回 true
     */
    boolean allowByRateLimit(String rawChannel) {
        int limit = properties.getCallback().getRateLimitPerSecond();
        long epochSecond = Instant.now().getEpochSecond();
        String key = RATE_KEY_PREFIX + rawChannel + ":" + epochSecond;
        try {
            Long count = redisTemplate.execute(RATE_SCRIPT, List.of(key), RATE_TTL_MS);
            return count == null || count <= limit;
        } catch (RuntimeException e) {
            log.warn("支付回调限流计数失败,降级放行 channel={}: {}", rawChannel,
                    PaymentSupport.safeMessage(e));
            return true;
        }
    }

    /**
     * 按渠道失败格式应答并写渠道记录(notify_id 置 NULL,尽力保留 external_notify_id 审计)。
     *
     * @param response         响应
     * @param alipay           是否支付宝渠道
     * @param status           微信失败 HTTP 状态码
     * @param processResult    处理结果码
     * @param message          对外错误文案
     * @param channelCode      渠道代码
     * @param externalNotifyId 原始通知 ID,未知可空
     */
    private void reject(HttpServletResponse response, boolean alipay, int status, String processResult,
                        String message, String channelCode, String externalNotifyId) throws IOException {
        callbackService.recordUnprocessed(channelCode, null, externalNotifyId, processResult, message);
        if (alipay) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("failure");
            return;
        }
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":\"FAIL\",\"message\":\"" + jsonEscape(message) + "\"}");
    }

    /** 未注册回调渠道应答:不落渠道记录(无合法渠道代码),明确拒绝而非静默放行 */
    private static void writeUnknownChannel(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":\"FAIL\",\"message\":\"不支持的回调渠道\"}");
    }

    /**
     * 归一化回调请求路径:去 contextPath、URL 解码(保留 +)、逐段去矩阵参数、折叠重复/尾随斜杠,
     * 使过滤器路径判定与 Spring MVC 路由匹配口径一致,防止 ;matrix 参数绕过防护。
     *
     * @param request 原始请求
     * @return 规范化路径(始终以 / 开头,非根路径无尾斜杠)
     */
    static String normalizeCallbackPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        String decoded;
        try {
            decoded = java.net.URLDecoder.decode(uri.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            decoded = uri;
        }
        if (decoded == null || decoded.isEmpty()) {
            return "/";
        }
        String[] segments = decoded.split("/", -1);
        StringBuilder normalized = new StringBuilder();
        for (String rawSegment : segments) {
            String segment = rawSegment;
            int semicolon = segment.indexOf(';');
            if (semicolon >= 0) {
                segment = segment.substring(0, semicolon);
            }
            if (segment.isEmpty()) {
                continue;
            }
            if (normalized.length() > 0) {
                normalized.append('/');
            }
            normalized.append(segment);
        }
        if (normalized.length() == 0) {
            return "/";
        }
        return "/" + normalized;
    }

    /**
     * 尽力解析原始通知 ID 供失败记录审计:支付宝取 notify_id,微信取原始 JSON 顶层 id。
     *
     * @param alipay  是否支付宝
     * @param rawBody 原始请求体
     * @return 原始通知 ID 或 null
     */
    private static String extractExternalNotifyId(boolean alipay, String rawBody) {
        if (alipay) {
            return PaymentSupport.bestEffortFormValue(rawBody, "notify_id");
        }
        return PaymentCallbackService.bestEffortWechatNotifyId(rawBody);
    }

    /**
     * JSON 字符串转义:错误文案仅内部常量,仍做转义保证非法响应体不出现。
     *
     * @param text 原始文案,可空
     * @return 转义后字符串
     */
    private static String jsonEscape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    /** 体积超限内部信号 */
    private static final class BodyTooLargeException extends RuntimeException {
    }

    /** 可重复读取请求体的包装器(回调控制器自行解析原始 body) */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        /** 缓存的原始请求体字节 */
        private final byte[] body;

        /**
         * 包装请求并缓存 body。
         *
         * @param request 原始请求
         * @param body    已读取且校验通过的请求体
         */
        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        /** 每次返回新的输入流,允许下游自行解析原始 body */
        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream input = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                /** 缓存流是否已读尽 */
                @Override
                public boolean isFinished() {
                    return input.available() == 0;
                }

                /** 同步读取场景始终可读 */
                @Override
                public boolean isReady() {
                    return true;
                }

                /** 同步读取场景不支持异步非阻塞监听 */
                @Override
                public void setReadListener(ReadListener readListener) {
                    // 同步读取场景不需要异步监听
                }

                /** 读取下一个字节 */
                @Override
                public int read() {
                    return input.read();
                }
            };
        }

        /** 字符流按 UTF-8 包装缓存 body */
        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }

        /** 长度改为缓存 body 长度 */
        @Override
        public int getContentLength() {
            return body.length;
        }

        /** 长度改为缓存 body 长度 */
        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
