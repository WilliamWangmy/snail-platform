package com.snail.platform.function.external.client;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.snail.platform.framework.core.util.SnailDateFormats;
import com.snail.platform.function.external.api.ChannelCloseRequest;
import com.snail.platform.function.external.api.ChannelCloseResult;
import com.snail.platform.function.external.api.ChannelCreateRequest;
import com.snail.platform.function.external.api.ChannelCreateResult;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ChannelNotification;
import com.snail.platform.function.external.api.ChannelNotifyRequest;
import com.snail.platform.function.external.api.ChannelQueryRequest;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.api.PaymentChannelPort;
import com.snail.platform.function.external.config.SnailExternalProperties;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/**
 * 职责:支付宝渠道客户端——按官方文档用 JDK HttpClient + RSA2 自建 WAP/APP 下单签名、查单、关单、
 * 异步通知验签与响应验签;协议细节全部收口在本类,不引入支付宝官方 SDK,不落密钥到快照。
 * 环境:SANDBOX 走 https://openapi-sandbox.dl.alipaydev.com/gateway.do,PROD 走 https://openapi.alipay.com/gateway.do。
 * 上游:payment 经 PaymentChannelPort 调用;下游:AbstractExternalClient 模板方法与支付宝网关。
 */
@Component
public class AlipayClient extends AbstractExternalClient implements PaymentChannelPort {

    /** 渠道代码 */
    public static final String CHANNEL_CODE = "ALIPAY";

    /** 生产网关 */
    static final String PROD_GATEWAY = "https://openapi.alipay.com/gateway.do";

    /** 沙箱网关 */
    static final String SANDBOX_GATEWAY = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";

    /** 网关响应成功码 */
    private static final String CODE_SUCCESS = "10000";

    /** 渠道无交易错误码 */
    private static final String SUB_CODE_TRADE_NOT_EXIST = "ACQ.TRADE_NOT_EXIST";

    /** 支付宝时区:Gmt+8,交易时间/过期时间按此格式化 */
    private static final ZoneId ALIPAY_ZONE = ZoneId.of("Asia/Shanghai");

    /** 支付宝时间格式 */
    private static final DateTimeFormatter ALIPAY_DATETIME = SnailDateFormats.DATETIME;

    /** 出站超时配置 */
    private final SnailExternalProperties properties;

    /** JDK HttpClient:连接超时按配置固定;请求超时按次设置 */
    private final HttpClient httpClient;

    /** 注入留痕账本与外部超时配置并创建 HTTP 客户端。 */
    public AlipayClient(ExternalCallLedger ledger, SnailExternalProperties properties) {
        super(ledger);
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getPayment().getConnectTimeoutMs()))
                .build();
    }

    @Override
    protected String vendor() {
        return "alipay";
    }

    @Override
    public String channelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public ChannelCreateResult createPayment(ChannelCreateRequest request) {
        ChannelCredential credential = requireCredential(request.credential());
        String terminal = request.terminal();
        if ("H5".equals(terminal)) {
            return invoke(new ExternalInvocation("create-payment", "payment", "payment-order", null,
                            createSnapshot(request)),
                    () -> buildWapPayment(request, credential));
        }
        if ("APP".equals(terminal)) {
            return invoke(new ExternalInvocation("create-payment", "payment", "payment-order", null,
                            createSnapshot(request)),
                    () -> buildAppPayment(request, credential));
        }
        throw new ExternalCallException("alipay", "create-payment", "支付宝不支持的支付端: " + terminal);
    }

    @Override
    public ChannelResult queryPayment(ChannelQueryRequest request) {
        ChannelCredential credential = requireCredential(request.credential());
        return invoke(new ExternalInvocation("query-payment", "payment", "payment-order", null,
                        "{\"out_trade_no\":\"" + jsonString(request.payNo()) + "\"}"),
                () -> doQuery(request, credential));
    }

    @Override
    public ChannelCloseResult closePayment(ChannelCloseRequest request) {
        ChannelCredential credential = requireCredential(request.credential());
        return invoke(new ExternalInvocation("close-payment", "payment", "payment-order", null,
                        "{\"out_trade_no\":\"" + jsonString(request.payNo()) + "\"}"),
                () -> doClose(request, credential));
    }

    @Override
    public ChannelNotification parseNotification(ChannelNotifyRequest request) {
        ChannelCredential credential = requireCredential(request.credential());
        Map<String, String> params = request.formParams();
        if (params == null || params.isEmpty()) {
            throw new ExternalCallException("alipay", "parse-notification", "支付宝通知参数为空");
        }
        String sign = params.get("sign");
        if (StrUtil.isBlank(sign)) {
            throw new ExternalCallException("alipay", "sign-verify", "支付宝通知缺少签名");
        }
        String content = signContentWithout(params, "sign", "sign_type");
        if (!verifyRsa2(content, sign, credential.platformPublicKey())) {
            throw new ExternalCallException("alipay", "sign-verify", "支付宝通知验签失败");
        }
        String notifyId = StrUtil.trimToNull(params.get("notify_id"));
        if (notifyId == null) {
            throw new ExternalCallException("alipay", "parse-notification", "支付宝通知 notify_id 为空");
        }
        String payNo = StrUtil.trimToNull(params.get("out_trade_no"));
        if (payNo == null) {
            throw new ExternalCallException("alipay", "parse-notification", "支付宝通知缺少 out_trade_no");
        }
        String appId = StrUtil.trimToNull(params.get("app_id"));
        if (appId == null || !matchesConfiguredAppId(appId, credential)) {
            throw new ExternalCallException("alipay", "business-verify", "支付宝通知 app_id 与渠道配置不一致");
        }
        String sellerId = StrUtil.trimToNull(params.get("seller_id"));
        if (StrUtil.isNotBlank(credential.merchantId())
                && !credential.merchantId().trim().equals(sellerId)) {
            throw new ExternalCallException("alipay", "business-verify", "支付宝通知 seller_id 与渠道配置不一致");
        }
        String tradeStatus = StrUtil.trimToNull(params.get("trade_status"));
        boolean success = "TRADE_SUCCESS".equals(tradeStatus) || "TRADE_FINISHED".equals(tradeStatus);
        Long amountFen = parseAmountFen(params.get("total_amount"));
        LocalDateTime paidTime = parseDateTime(params.get("gmt_payment"));
        return new ChannelNotification(CHANNEL_CODE, payNo, StrUtil.trimToNull(params.get("trade_no")),
                amountFen, "CNY", paidTime, success, tradeStatus, notifyId, notifyId, appId, sellerId);
    }

    /**
     * 构造支付宝 WAP 支付跳转 URL:return_url 与 notify_url 作为公共参数与 biz_content 同级参与排序签名。
     *
     * @param request    下单入参
     * @param credential 渠道凭据
     * @return H5_REDIRECT 载荷(payUrl)
     */
    private ChannelCreateResult buildWapPayment(ChannelCreateRequest request, ChannelCredential credential) {
        requireText(credential.appIdH5(), "支付宝 H5 appId 未配置");
        requireText(request.h5ReturnUrl(), "H5 回跳地址未配置");
        requireText(request.notifyUrl(), "回调地址未配置");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("app_id", credential.appIdH5());
        params.put("method", "alipay.trade.wap.pay");
        params.put("format", "JSON");
        params.put("charset", "UTF-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", LocalDateTime.now(ALIPAY_ZONE).format(ALIPAY_DATETIME));
        params.put("version", "1.0");
        params.put("notify_url", request.notifyUrl());
        params.put("return_url", request.h5ReturnUrl());
        JSONObject biz = new JSONObject();
        biz.set("out_trade_no", request.payNo());
        biz.set("total_amount", formatYuan(request.amountFen()));
        biz.set("subject", sanitizeTitle(request.title(), 256));
        biz.set("product_code", "QUICK_WAP_WAY");
        biz.set("quit_url", request.h5ReturnUrl());
        if (request.expireTime() != null) {
            biz.set("time_expire", request.expireTime().format(ALIPAY_DATETIME));
        }
        params.put("biz_content", biz.toString());
        String signedUrl = gatewayUrl(request.environment()) + "?" + signAndEncode(params, credential);
        return ChannelCreateResult.h5Redirect(signedUrl);
    }

    /**
     * 构造支付宝 App 支付 orderStr:本地签名生成,notify_url 为公共参数,return_url 不参与。
     *
     * @param request    下单入参
     * @param credential 渠道凭据
     * @return ALIPAY_APP 载荷(orderStr)
     */
    private ChannelCreateResult buildAppPayment(ChannelCreateRequest request, ChannelCredential credential) {
        requireText(credential.appIdApp(), "支付宝 App appId 未配置");
        requireText(request.notifyUrl(), "回调地址未配置");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("app_id", credential.appIdApp());
        params.put("method", "alipay.trade.app.pay");
        params.put("format", "JSON");
        params.put("charset", "UTF-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", LocalDateTime.now(ALIPAY_ZONE).format(ALIPAY_DATETIME));
        params.put("version", "1.0");
        params.put("notify_url", request.notifyUrl());
        JSONObject biz = new JSONObject();
        biz.set("out_trade_no", request.payNo());
        biz.set("total_amount", formatYuan(request.amountFen()));
        biz.set("subject", sanitizeTitle(request.title(), 256));
        biz.set("product_code", "QUICK_MSECURITY_PAY");
        if (request.expireTime() != null) {
            biz.set("time_expire", request.expireTime().format(ALIPAY_DATETIME));
        }
        params.put("biz_content", biz.toString());
        return ChannelCreateResult.alipayApp(signAndEncode(params, credential));
    }

    /** 调 alipay.trade.query 并校验响应签名,映射交易状态 */
    private ChannelResult doQuery(ChannelQueryRequest request, ChannelCredential credential) {
        String appId = resolveAppId(request.terminal(), credential);
        Map<String, String> params = commonParams(appId, "alipay.trade.query", credential);
        JSONObject biz = new JSONObject();
        biz.set("out_trade_no", request.payNo());
        params.put("biz_content", biz.toString());
        String body = postGateway(request.environment(), params, credential);
        JSONObject node = verifyAndExtractResponse(body, "alipay_trade_query_response", credential);
        String code = node.getStr("code");
        if (!CODE_SUCCESS.equals(code)) {
            String subCode = node.getStr("sub_code");
            if (SUB_CODE_TRADE_NOT_EXIST.equals(subCode)) {
                return ChannelResult.of(ChannelResult.State.NOT_EXIST, subCode, node.getStr("sub_msg"));
            }
            throw new ExternalCallException("alipay", "query-payment",
                    "支付宝查单失败:" + firstNonBlank(subCode, code) + " " + StrUtil.nullToEmpty(node.getStr("sub_msg")));
        }
        String tradeStatus = StrUtil.trimToNull(node.getStr("trade_status"));
        ChannelResult.State state = switch (tradeStatus == null ? "" : tradeStatus) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> ChannelResult.State.PAID;
            case "WAIT_BUYER_PAY" -> ChannelResult.State.PENDING;
            case "TRADE_CLOSED" -> ChannelResult.State.CLOSED;
            default -> ChannelResult.State.FAILED;
        };
        return new ChannelResult(state, StrUtil.trimToNull(node.getStr("trade_no")),
                parseDateTime(node.getStr("send_pay_date")), tradeStatus, null);
    }

    /** 调 alipay.trade.close 并校验响应签名,映射关单结果 */
    private ChannelCloseResult doClose(ChannelCloseRequest request, ChannelCredential credential) {
        String appId = resolveAppId(request.terminal(), credential);
        Map<String, String> params = commonParams(appId, "alipay.trade.close", credential);
        JSONObject biz = new JSONObject();
        biz.set("out_trade_no", request.payNo());
        params.put("biz_content", biz.toString());
        String body = postGateway(request.environment(), params, credential);
        JSONObject node = verifyAndExtractResponse(body, "alipay_trade_close_response", credential);
        String code = node.getStr("code");
        if (CODE_SUCCESS.equals(code)) {
            return ChannelCloseResult.closed("SUCCESS");
        }
        String subCode = node.getStr("sub_code");
        if (SUB_CODE_TRADE_NOT_EXIST.equals(subCode)) {
            return ChannelCloseResult.notExist(subCode);
        }
        // 状态类错误(已支付/状态非法)不盲目置关闭:由调用方查单确认后决定
        throw new ExternalCallException("alipay", "close-payment",
                "支付宝关单失败:" + firstNonBlank(subCode, code) + " " + StrUtil.nullToEmpty(node.getStr("sub_msg")));
    }

    /** 组装公共请求参数 */
    private Map<String, String> commonParams(String appId, String method, ChannelCredential credential) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("app_id", appId);
        params.put("method", method);
        params.put("format", "JSON");
        params.put("charset", "UTF-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", LocalDateTime.now(ALIPAY_ZONE).format(ALIPAY_DATETIME));
        params.put("version", "1.0");
        return params;
    }

    /** 表单 POST 到支付宝网关并返回响应原文 */
    private String postGateway(String environment, Map<String, String> params, ChannelCredential credential) {
        String signedQuery = signAndEncode(params, credential);
        HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(gatewayUrl(environment)))
                .timeout(Duration.ofMillis(properties.getPayment().getRequestTimeoutMs()))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(signedQuery))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(httpRequest,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ExternalCallException("alipay", "http", "支付宝网关 HTTP " + response.statusCode());
            }
            return response.body();
        } catch (ExternalCallException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExternalCallException("alipay", "http", "支付宝网关调用被中断");
        } catch (Exception e) {
            throw new ExternalCallException("alipay", "http",
                    "支付宝网关调用失败:" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /** 验签并提取响应节点原文(响应验签必须基于节点原始 JSON 文本,不能重序列化) */
    private JSONObject verifyAndExtractResponse(String body, String nodeName, ChannelCredential credential) {
        String rawNode = extractJsonObject(body, nodeName);
        if (rawNode == null) {
            throw new ExternalCallException("alipay", "verify-response", "支付宝响应缺少节点 " + nodeName);
        }
        String sign = null;
        try {
            sign = JSONUtil.parseObj(body).getStr("sign");
        } catch (Exception e) {
            throw new ExternalCallException("alipay", "verify-response", "支付宝响应不是合法 JSON");
        }
        if (StrUtil.isBlank(sign) || !verifyRsa2(rawNode, sign, credential.platformPublicKey())) {
            throw new ExternalCallException("alipay", "verify-response", "支付宝响应验签失败");
        }
        try {
            return JSONUtil.parseObj(rawNode);
        } catch (Exception e) {
            throw new ExternalCallException("alipay", "verify-response", "支付宝响应节点不是合法 JSON");
        }
    }

    /** 拼装签名参数串并返回 URL 编码查询串(含 sign) */
    static String signAndEncode(Map<String, String> params, ChannelCredential credential) {
        Map<String, String> signed = new LinkedHashMap<>(params);
        String content = signContentWithout(signed, "sign");
        signed.put("sign", signRsa2(content, credential.merchantPrivateKey()));
        StringBuilder encoded = new StringBuilder();
        for (Map.Entry<String, String> entry : signed.entrySet()) {
            if (encoded.length() > 0) {
                encoded.append('&');
            }
            encoded.append(urlEncode(entry.getKey())).append('=').append(urlEncode(entry.getValue()));
        }
        return encoded.toString();
    }

    /** 排序待签名串:剔除指定键与空值后按参数名 ASCII 升序拼 k=v&... */
    static String signContentWithout(Map<String, String> params, String... excludedKeys) {
        TreeMap<String, String> sorted = new TreeMap<>();
        java.util.Set<String> excluded = java.util.Set.of(excludedKeys);
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (excluded.contains(entry.getKey()) || StrUtil.isBlank(entry.getValue())) {
                continue;
            }
            sorted.put(entry.getKey(), entry.getValue());
        }
        StringBuilder content = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (content.length() > 0) {
                content.append('&');
            }
            content.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return content.toString();
    }

    /** RSA2(SHA256withRSA)签名,Base64 输出 */
    static String signRsa2(String content, String privateKeyPem) {
        try {
            PrivateKey privateKey = parsePrivateKey(privateKeyPem);
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey);
            signature.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (Exception e) {
            throw new ExternalCallException("alipay", "sign", "支付宝请求签名失败");
        }
    }

    /** RSA2(SHA256withRSA)验签 */
    static boolean verifyRsa2(String content, String signBase64, String publicKeyPem) {
        try {
            PublicKey publicKey = parsePublicKey(publicKeyPem);
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(publicKey);
            signature.update(content.getBytes(StandardCharsets.UTF_8));
            return signature.verify(Base64.getDecoder().decode(signBase64.trim()));
        } catch (Exception e) {
            return false;
        }
    }

    /** 解析 RSA 私钥:支持 PKCS8 PEM 或纯 Base64(支付宝应用私钥) */
    private static PrivateKey parsePrivateKey(String key) {
        if (StrUtil.isBlank(key)) {
            throw new IllegalArgumentException("私钥为空");
        }
        try {
            String base64 = key
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s+", "");
            return KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            throw new IllegalArgumentException("私钥格式不正确", e);
        }
    }

    /** 解析 RSA 公钥:支持 X.509 PEM 或纯 Base64(支付宝公钥) */
    private static PublicKey parsePublicKey(String key) {
        if (StrUtil.isBlank(key)) {
            throw new IllegalArgumentException("公钥为空");
        }
        try {
            String base64 = key
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s+", "");
            return KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            throw new IllegalArgumentException("公钥格式不正确", e);
        }
    }

    /**
     * 从响应 JSON 原文中截取指定键对应的 JSON 对象原文:按括号配对扫描并感知字符串/转义,避免重序列化改变签名原文。
     *
     * @param body    响应原文
     * @param nodeKey 节点键名,如 alipay_trade_query_response
     * @return 节点对象原文(含花括号),找不到返回 null
     */
    static String extractJsonObject(String body, String nodeKey) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        String marker = "\"" + nodeKey + "\"";
        int keyIndex = body.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int colon = body.indexOf(':', keyIndex + marker.length());
        if (colon < 0) {
            return null;
        }
        int start = colon + 1;
        while (start < body.length() && Character.isWhitespace(body.charAt(start))) {
            start++;
        }
        if (start >= body.length() || body.charAt(start) != '{') {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < body.length(); i++) {
            char c = body.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return body.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    /** 按端解析支付宝应用 ID:优先对应端配置,缺省回退另一端(兼容两端共用 appId 场景) */
    private static String resolveAppId(String terminal, ChannelCredential credential) {
        if ("APP".equals(terminal)) {
            return firstNonBlank(credential.appIdApp(), credential.appIdH5());
        }
        return firstNonBlank(credential.appIdH5(), credential.appIdApp());
    }

    /** 通知 app_id 是否属于当前渠道配置的 H5/App appId */
    private static boolean matchesConfiguredAppId(String appId, ChannelCredential credential) {
        return appId.equals(StrUtil.trimToNull(credential.appIdH5()))
                || appId.equals(StrUtil.trimToNull(credential.appIdApp()));
    }

    /**
     * 渠道网关地址选择:仅接受规范值 PROD/SANDBOX,其它值(含小写/空白/未知)明确拒绝而非默认沙箱。
     *
     * @param environment 渠道环境
     * @return 网关地址
     */
    static String gatewayUrl(String environment) {
        if ("PROD".equals(environment)) {
            return PROD_GATEWAY;
        }
        if ("SANDBOX".equals(environment)) {
            return SANDBOX_GATEWAY;
        }
        throw new ExternalCallException("alipay", "config", "不支持的支付宝环境: " + environment);
    }

    /** 分转元字符串(两位小数) */
    static String formatYuan(long amountFen) {
        if (amountFen <= 0) {
            throw new IllegalArgumentException("金额必须大于 0");
        }
        return BigDecimal.valueOf(amountFen, 2).toPlainString();
    }

    /** 元字符串精确转分;非法格式/负数由调用方转为渠道异常 */
    static Long parseAmountFen(String amount) {
        if (StrUtil.isBlank(amount)) {
            return null;
        }
        try {
            return new BigDecimal(amount.trim()).movePointRight(2).longValueExact();
        } catch (Exception e) {
            return null;
        }
    }

    /** 支付宝时间文本(yyyy-MM-dd HH:mm:ss)解析,空/非法返回 null */
    static LocalDateTime parseDateTime(String text) {
        if (StrUtil.isBlank(text)) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.trim(), ALIPAY_DATETIME);
        } catch (Exception e) {
            return null;
        }
    }

    /** 标题清理:去控制字符并截断,防渠道特殊字符导致协议异常(实现复用 PaymentClientSupport) */
    static String sanitizeTitle(String title, int maxLength) {
        return PaymentClientSupport.sanitizeTitle(title, maxLength);
    }

    /** 下单流水快照:只含非敏感订单字段,凭据/标题原文不落库 */
    private static String createSnapshot(ChannelCreateRequest request) {
        return "{\"out_trade_no\":\"" + jsonString(request.payNo())
                + "\",\"terminal\":\"" + jsonString(request.terminal())
                + "\",\"amount_fen\":" + request.amountFen() + "}";
    }

    private static ChannelCredential requireCredential(ChannelCredential credential) {
        if (credential == null) {
            throw new ExternalCallException("alipay", "config", "支付宝渠道凭据缺失");
        }
        return credential;
    }

    private static void requireText(String value, String message) {
        if (StrUtil.isBlank(value)) {
            throw new ExternalCallException("alipay", "config", message);
        }
    }

    private static String firstNonBlank(String first, String second) {
        return StrUtil.isNotBlank(first) ? first : second;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
