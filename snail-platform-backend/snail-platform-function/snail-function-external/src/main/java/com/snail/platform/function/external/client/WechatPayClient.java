package com.snail.platform.function.external.client;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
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
import com.wechat.pay.java.core.Config;
import com.wechat.pay.java.core.http.DefaultHttpClientBuilder;
import com.wechat.pay.java.core.http.HttpClient;
import com.wechat.pay.java.core.RSAPublicKeyConfig;
import com.wechat.pay.java.core.exception.DecryptionException;
import com.wechat.pay.java.core.exception.MalformedMessageException;
import com.wechat.pay.java.core.exception.ServiceException;
import com.wechat.pay.java.core.exception.ValidationException;
import com.wechat.pay.java.core.notification.NotificationParser;
import com.wechat.pay.java.core.notification.RSAPublicKeyNotificationConfig;
import com.wechat.pay.java.core.notification.RequestParam;
import com.wechat.pay.java.service.payments.app.AppServiceExtension;
import com.wechat.pay.java.service.payments.app.model.SceneInfo;
import com.wechat.pay.java.service.payments.h5.model.Amount;
import com.wechat.pay.java.service.payments.h5.H5Service;
import com.wechat.pay.java.service.payments.h5.model.CloseOrderRequest;
import com.wechat.pay.java.service.payments.h5.model.PrepayRequest;
import com.wechat.pay.java.service.payments.h5.model.QueryOrderByOutTradeNoRequest;
import com.wechat.pay.java.service.payments.model.Transaction;
import com.wechat.pay.java.service.payments.model.TransactionAmount;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 职责:微信支付 APIv3 渠道客户端——使用官方 wechatpay-java 0.2.17 公钥模式:
 * RSAPublicKeyConfig 构建服务、RSAPublicKeyNotificationConfig + NotificationParser 验签解密回调、
 * 从同一原始 body 解析顶层通知 id 并校验非空;协议细节与 SDK 全部收口在本类。
 * 环境:PROD 与 TEST(联调测试)均调用生产接口,不提供 mock 通道。
 * 上游:payment 经 PaymentChannelPort 调用;下游:wechatpay-java SDK 与 AbstractExternalClient 模板方法。
 */
@Component
public class WechatPayClient extends AbstractExternalClient implements PaymentChannelPort {

    /** 渠道代码 */
    public static final String CHANNEL_CODE = "WECHAT";

    /** 微信回调签名类型(SDK 固定) */
    private static final String SIGN_TYPE = "WECHATPAY2-SHA256-RSA2048";

    /** 微信支付接口要求的时间格式(RFC3339,东八区) */
    private static final DateTimeFormatter WECHAT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    /** 东八区:微信交易时间/过期时间按北京时间提交 */
    private static final ZoneId CHINA_ZONE = ZoneId.of("Asia/Shanghai");

    /** 渠道无订单错误码 */
    private static final String ERROR_ORDER_NOT_EXISTS = "ORDER_NOT_EXISTS";

    /** 订单已关闭错误码 */
    private static final String ERROR_ORDER_CLOSED = "ORDER_CLOSED";

    /** 出站超时配置 */
    private final SnailExternalProperties properties;

    /** 注入留痕账本与外部超时配置并校验超时参数。 */
    public WechatPayClient(ExternalCallLedger ledger, SnailExternalProperties properties) {
        super(ledger);
        this.properties = properties;
        // 超时取自 snail.external.payment,在每次构建 SDK 客户端时传入
        if (properties.getPayment().getConnectTimeoutMs() <= 0
                || properties.getPayment().getRequestTimeoutMs() <= 0) {
            throw new IllegalStateException("snail.external.payment 超时配置必须大于 0");
        }
    }

    @Override
    protected String vendor() {
        return "wechatpay";
    }

    @Override
    public String channelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public ChannelCreateResult createPayment(ChannelCreateRequest request) {
        ChannelCredential credential = requireCredential(request.credential());
        return invoke(new ExternalInvocation("create-payment", "payment", "payment-order", null,
                        createSnapshot(request)),
                () -> doCreate(request, credential));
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
        String rawBody = request.rawBody();
        if (StrUtil.isBlank(rawBody)) {
            throw new ExternalCallException("wechatpay", "parse-notification", "微信通知 body 为空");
        }
        Map<String, String> headers = request.headers() == null ? Map.of() : request.headers();
        String timestamp = header(headers, "wechatpay-timestamp");
        String nonce = header(headers, "wechatpay-nonce");
        String signature = header(headers, "wechatpay-signature");
        String serial = header(headers, "wechatpay-serial");
        String signType = header(headers, "wechatpay-signature-type");
        if (StrUtil.isBlank(signType)) {
            signType = SIGN_TYPE;
        }
        Transaction transaction;
        try {
            NotificationParser parser = buildNotificationParser(credential);
            RequestParam requestParam = new RequestParam.Builder()
                    .serialNumber(serial)
                    .nonce(nonce)
                    .signature(signature)
                    .timestamp(timestamp)
                    .signType(signType)
                    .body(rawBody)
                    .build();
            transaction = parser.parse(requestParam, Transaction.class);
        } catch (ValidationException e) {
            throw new ExternalCallException("wechatpay", "sign-verify", "微信通知验签失败");
        } catch (DecryptionException | MalformedMessageException e) {
            throw new ExternalCallException("wechatpay", "parse-notification", "微信通知解密/解析失败");
        } catch (RuntimeException e) {
            throw new ExternalCallException("wechatpay", "parse-notification",
                    "微信通知解析失败:" + (e.getMessage() == null ? e.getClass().getSimpleName() : "格式错误"));
        }
        // 设计口径:NotificationParser 只返回解密资源对象,外层通知 id/event_type 必须从同一原始 body 解析
        JSONObject outer;
        try {
            outer = JSONUtil.parseObj(rawBody);
        } catch (Exception e) {
            throw new ExternalCallException("wechatpay", "parse-notification", "微信外层通知 JSON 解析失败");
        }
        String notifyId = StrUtil.trimToNull(outer.getStr("id"));
        if (notifyId == null) {
            throw new ExternalCallException("wechatpay", "parse-notification", "微信外层通知 id 为空");
        }
        String eventType = StrUtil.trimToNull(outer.getStr("event_type"));
        Transaction.TradeStateEnum tradeState = transaction.getTradeState();
        String rawStatus = tradeState == null ? null : tradeState.name();
        boolean success = "TRANSACTION.SUCCESS".equals(eventType)
                && tradeState == Transaction.TradeStateEnum.SUCCESS;
        TransactionAmount amount = transaction.getAmount();
        Long amountFen = amount == null || amount.getTotal() == null ? null : amount.getTotal().longValue();
        LocalDateTime paidTime = parseWechatTime(transaction.getSuccessTime());
        return new ChannelNotification(CHANNEL_CODE, transaction.getOutTradeNo(), transaction.getTransactionId(),
                amountFen, amount == null ? null : amount.getCurrency(), paidTime, success, rawStatus,
                notifyId, notifyId, transaction.getAppid(), transaction.getMchid());
    }

    /** 按端下单:H5 / 小程序 JSAPI / APP,分别返回统一拉起载荷 */
    private ChannelCreateResult doCreate(ChannelCreateRequest request, ChannelCredential credential) {
        Config config = buildConfig(credential);
        String terminal = request.terminal();
        int total = toWechatAmount(request.amountFen());
        if ("H5".equals(terminal)) {
            PaymentClientSupport.requireText(credential.appIdH5(), "微信 H5 appId 未配置");
            PaymentClientSupport.requireText(request.h5ReturnUrl(), "H5 回跳地址未配置");
            H5Service service = new H5Service.Builder().config(config).httpClient(buildHttpClient(config)).build();
            PrepayRequest prepay = new PrepayRequest();
            prepay.setAppid(credential.appIdH5());
            prepay.setMchid(credential.merchantId());
            prepay.setDescription(PaymentClientSupport.sanitizeTitle(request.title(), 127));
            prepay.setOutTradeNo(request.payNo());
            prepay.setTimeExpire(formatWechatTime(request.expireTime()));
            prepay.setNotifyUrl(request.notifyUrl());
            Amount amount = new Amount();
            amount.setTotal(total);
            amount.setCurrency("CNY");
            prepay.setAmount(amount);
            com.wechat.pay.java.service.payments.h5.model.SceneInfo sceneInfo =
                    new com.wechat.pay.java.service.payments.h5.model.SceneInfo();
            sceneInfo.setPayerClientIp(request.clientIp());
            com.wechat.pay.java.service.payments.h5.model.H5Info h5Info =
                    new com.wechat.pay.java.service.payments.h5.model.H5Info();
            h5Info.setType("Wap");
            sceneInfo.setH5Info(h5Info);
            prepay.setSceneInfo(sceneInfo);
            com.wechat.pay.java.service.payments.h5.model.PrepayResponse response = service.prepay(prepay);
            String h5Url = response == null ? null : response.getH5Url();
            if (StrUtil.isBlank(h5Url)) {
                throw new ExternalCallException("wechatpay", "create-payment", "微信 H5 下单未返回 h5_url");
            }
            String redirectUrl = request.h5ReturnUrl();
            String sep = h5Url.contains("?") ? "&" : "?";
            return ChannelCreateResult.h5Redirect(h5Url + sep + "redirect_url="
                    + PaymentClientSupport.urlEncode(redirectUrl));
        }
        if ("MINIAPP".equals(terminal)) {
            PaymentClientSupport.requireText(credential.appIdMiniapp(), "微信小程序 appId 未配置");
            PaymentClientSupport.requireText(request.payerOpenid(), "微信小程序付款人 openid 未绑定");
            JsapiServiceExtensionBridge bridge = buildJsapi(config, credential, request, total);
            return ChannelCreateResult.wechatMiniapp(bridge.appId(), bridge.timeStamp(), bridge.nonceStr(),
                    bridge.packageValue(), bridge.signType(), bridge.paySign());
        }
        if ("APP".equals(terminal)) {
            PaymentClientSupport.requireText(credential.appIdApp(), "微信 App appId 未配置");
            com.wechat.pay.java.service.payments.app.model.PrepayRequest prepay =
                    new com.wechat.pay.java.service.payments.app.model.PrepayRequest();
            prepay.setAppid(credential.appIdApp());
            prepay.setMchid(credential.merchantId());
            prepay.setDescription(PaymentClientSupport.sanitizeTitle(request.title(), 127));
            prepay.setOutTradeNo(request.payNo());
            prepay.setTimeExpire(formatWechatTime(request.expireTime()));
            prepay.setNotifyUrl(request.notifyUrl());
            com.wechat.pay.java.service.payments.app.model.Amount amount =
                    new com.wechat.pay.java.service.payments.app.model.Amount();
            amount.setTotal(total);
            amount.setCurrency("CNY");
            prepay.setAmount(amount);
            SceneInfo sceneInfo = new SceneInfo();
            sceneInfo.setPayerClientIp(request.clientIp());
            prepay.setSceneInfo(sceneInfo);
            AppServiceExtension service = new AppServiceExtension.Builder().config(config)
                    .httpClient(buildHttpClient(config)).build();
            com.wechat.pay.java.service.payments.app.model.PrepayWithRequestPaymentResponse response =
                    service.prepayWithRequestPayment(prepay);
            if (response == null || StrUtil.isBlank(response.getPrepayId())) {
                throw new ExternalCallException("wechatpay", "create-payment", "微信 App 下单未返回 prepay_id");
            }
            return ChannelCreateResult.wechatApp(response.getAppid(), response.getPartnerId(),
                    response.getPrepayId(), response.getPackageVal(), response.getNonceStr(),
                    response.getTimestamp(), response.getSign());
        }
        throw new ExternalCallException("wechatpay", "create-payment", "微信不支持的支付端: " + terminal);
    }

    /** 小程序 JSAPI 下单并生成调起参数(SDK Extension 负责签名) */
    private JsapiServiceExtensionBridge buildJsapi(Config config, ChannelCredential credential,
                                                   ChannelCreateRequest request, int total) {
        com.wechat.pay.java.service.payments.jsapi.model.PrepayRequest prepay =
                new com.wechat.pay.java.service.payments.jsapi.model.PrepayRequest();
        prepay.setAppid(credential.appIdMiniapp());
        prepay.setMchid(credential.merchantId());
        prepay.setDescription(PaymentClientSupport.sanitizeTitle(request.title(), 127));
        prepay.setOutTradeNo(request.payNo());
        prepay.setTimeExpire(formatWechatTime(request.expireTime()));
        prepay.setNotifyUrl(request.notifyUrl());
        com.wechat.pay.java.service.payments.jsapi.model.Amount amount =
                new com.wechat.pay.java.service.payments.jsapi.model.Amount();
        amount.setTotal(total);
        amount.setCurrency("CNY");
        prepay.setAmount(amount);
        com.wechat.pay.java.service.payments.jsapi.model.Payer payer =
                new com.wechat.pay.java.service.payments.jsapi.model.Payer();
        payer.setOpenid(request.payerOpenid());
        prepay.setPayer(payer);
        com.wechat.pay.java.service.payments.jsapi.JsapiServiceExtension service =
                new com.wechat.pay.java.service.payments.jsapi.JsapiServiceExtension.Builder()
                        .config(config).httpClient(buildHttpClient(config)).build();
        com.wechat.pay.java.service.payments.jsapi.model.PrepayWithRequestPaymentResponse response =
                service.prepayWithRequestPayment(prepay);
        if (response == null || StrUtil.isBlank(response.getPaySign())) {
            throw new ExternalCallException("wechatpay", "create-payment", "微信小程序下单未返回调起参数");
        }
        return new JsapiServiceExtensionBridge(response.getAppId(), response.getTimeStamp(),
                response.getNonceStr(), response.getPackageVal(), response.getSignType(), response.getPaySign());
    }

    /** 查单:按 out_trade_no 查询并映射 trade_state */
    private ChannelResult doQuery(ChannelQueryRequest request, ChannelCredential credential) {
        Config config = buildConfig(credential);
        H5Service service = new H5Service.Builder().config(config).httpClient(buildHttpClient(config)).build();
        QueryOrderByOutTradeNoRequest query = new QueryOrderByOutTradeNoRequest();
        query.setOutTradeNo(request.payNo());
        query.setMchid(credential.merchantId());
        try {
            Transaction transaction = service.queryOrderByOutTradeNo(query);
            Transaction.TradeStateEnum tradeState = transaction.getTradeState();
            String rawStatus = tradeState == null ? null : tradeState.name();
            ChannelResult.State state = switch (tradeState == null ? "" : rawStatus) {
                case "SUCCESS" -> ChannelResult.State.PAID;
                case "NOTPAY", "USERPAYING", "ACCEPT" -> ChannelResult.State.PENDING;
                case "CLOSED", "REVOKED", "PAYERROR", "REFUND" -> ChannelResult.State.CLOSED;
                default -> ChannelResult.State.FAILED;
            };
            String tradeNo = transaction.getTransactionId();
            LocalDateTime paidTime = parseWechatTime(transaction.getSuccessTime());
            return new ChannelResult(state, tradeNo, paidTime, rawStatus, transaction.getTradeStateDesc());
        } catch (ServiceException e) {
            if (isOrderNotExist(e)) {
                return ChannelResult.of(ChannelResult.State.NOT_EXIST, e.getErrorCode(), e.getErrorMessage());
            }
            throw e;
        }
    }

    /** 关单:成功即 closed;渠道无单/已关闭视为不可支付;其它业务错误上抛由调用方保待支付 */
    private ChannelCloseResult doClose(ChannelCloseRequest request, ChannelCredential credential) {
        Config config = buildConfig(credential);
        H5Service service = new H5Service.Builder().config(config).httpClient(buildHttpClient(config)).build();
        CloseOrderRequest close = new CloseOrderRequest();
        close.setOutTradeNo(request.payNo());
        close.setMchid(credential.merchantId());
        try {
            service.closeOrder(close);
            return ChannelCloseResult.closed("SUCCESS");
        } catch (ServiceException e) {
            if (isOrderNotExist(e)) {
                return ChannelCloseResult.notExist(e.getErrorCode());
            }
            if (ERROR_ORDER_CLOSED.equals(e.getErrorCode())) {
                return ChannelCloseResult.alreadyClosed(e.getErrorCode());
            }
            throw e;
        }
    }

    /** 构建微信支付公钥模式 SDK 配置(凭据只驻本次调用内存,不缓存/不落日志) */
    private static Config buildConfig(ChannelCredential credential) {
        requireCredentialField(credential.merchantId(), "微信商户号未配置");
        requireCredentialField(credential.merchantCertSerial(), "微信商户证书序列号未配置");
        requireCredentialField(credential.wechatPublicKeyId(), "微信支付公钥 ID 未配置");
        requireCredentialField(credential.merchantPrivateKey(), "微信商户私钥未配置");
        requireCredentialField(credential.platformPublicKey(), "微信支付公钥未配置");
        requireCredentialField(credential.apiV3Key(), "微信 APIv3 密钥未配置");
        return new RSAPublicKeyConfig.Builder()
                .merchantId(credential.merchantId())
                .privateKey(normalizePrivateKey(credential.merchantPrivateKey()))
                .merchantSerialNumber(credential.merchantCertSerial())
                .publicKey(normalizePublicKey(credential.platformPublicKey()))
                .publicKeyId(credential.wechatPublicKeyId())
                .apiV3Key(credential.apiV3Key())
                .build();
    }

    /** 构建回调验签解密解析器(公钥模式) */
    private static NotificationParser buildNotificationParser(ChannelCredential credential) {
        requireCredentialField(credential.platformPublicKey(), "微信支付公钥未配置");
        requireCredentialField(credential.wechatPublicKeyId(), "微信支付公钥 ID 未配置");
        requireCredentialField(credential.apiV3Key(), "微信 APIv3 密钥未配置");
        RSAPublicKeyNotificationConfig notificationConfig = new RSAPublicKeyNotificationConfig.Builder()
                .publicKey(normalizePublicKey(credential.platformPublicKey()))
                .publicKeyId(credential.wechatPublicKeyId())
                .apiV3Key(credential.apiV3Key())
                .build();
        return new NotificationParser(notificationConfig);
    }

    /** 构建带受控超时的 SDK HTTP 客户端:连接/读写超时来自 snail.external.payment */
    private HttpClient buildHttpClient(Config config) {
        return new DefaultHttpClientBuilder()
                .config(config)
                .connectTimeoutMs(properties.getPayment().getConnectTimeoutMs())
                .writeTimeoutMs(properties.getPayment().getRequestTimeoutMs())
                .readTimeoutMs(properties.getPayment().getRequestTimeoutMs())
                .build();
    }

    /** 私钥 PEM 归一:已有 PEM 头直接使用,否则补 BEGIN/END PRIVATE KEY 包裹 */
    private static String normalizePrivateKey(String key) {
        if (key.contains("-----BEGIN")) {
            return key;
        }
        return "-----BEGIN PRIVATE KEY-----\n" + wrapBase64(key) + "\n-----END PRIVATE KEY-----";
    }

    /** 公钥 PEM 归一:已有 PEM 头直接使用,否则补 BEGIN/END PUBLIC KEY 包裹 */
    private static String normalizePublicKey(String key) {
        if (key.contains("-----BEGIN")) {
            return key;
        }
        return "-----BEGIN PUBLIC KEY-----\n" + wrapBase64(key) + "\n-----END PUBLIC KEY-----";
    }

    /** 纯 Base64 去空白后按 64 字符折行,满足 PEM 解析要求 */
    private static String wrapBase64(String key) {
        String compact = key.replaceAll("\\s+", "");
        StringBuilder wrapped = new StringBuilder(compact.length() + compact.length() / 64 * 2);
        for (int i = 0; i < compact.length(); i += 64) {
            if (wrapped.length() > 0) {
                wrapped.append('\n');
            }
            wrapped.append(compact, i, Math.min(compact.length(), i + 64));
        }
        return wrapped.toString();
    }

    /** 取请求头(键不区分大小写) */
    private static String header(Map<String, String> headers, String name) {
        String direct = headers.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** 渠道订单不存在判定 */
    private static boolean isOrderNotExist(ServiceException e) {
        return ERROR_ORDER_NOT_EXISTS.equals(e.getErrorCode())
                || "RESOURCE_NOT_EXISTS".equals(e.getErrorCode());
    }

    /** 金额分转微信整数分,超 int 上限直接拒绝 */
    private static int toWechatAmount(long amountFen) {
        if (amountFen <= 0 || amountFen > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("金额超出微信支付允许范围");
        }
        return (int) amountFen;
    }

    /** 过期时间格式化为微信要求的 RFC3339(东八区) */
    private static String formatWechatTime(LocalDateTime expireTime) {
        if (expireTime == null) {
            return null;
        }
        return ZonedDateTime.of(expireTime, CHINA_ZONE).format(WECHAT_TIME);
    }

    /** 解析微信 RFC3339 时间(东八区)为本地时间 */
    static LocalDateTime parseWechatTime(String text) {
        if (StrUtil.isBlank(text)) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text.trim()).atZoneSameInstant(CHINA_ZONE).toLocalDateTime();
        } catch (Exception e) {
            return null;
        }
    }

    /** 下单流水快照:只含非敏感订单字段,凭据/标题不外落 */
    private static String createSnapshot(ChannelCreateRequest request) {
        return "{\"out_trade_no\":\"" + jsonString(request.payNo())
                + "\",\"terminal\":\"" + jsonString(request.terminal())
                + "\",\"amount_fen\":" + request.amountFen() + "}";
    }

    private static ChannelCredential requireCredential(ChannelCredential credential) {
        if (credential == null) {
            throw new ExternalCallException("wechatpay", "config", "微信渠道凭据缺失");
        }
        return credential;
    }

    private static void requireCredentialField(String value, String message) {
        if (StrUtil.isBlank(value)) {
            throw new ExternalCallException("wechatpay", "config", message);
        }
    }

    /** 小程序调起参数中间载体,避免在内部桥接方法间传递多个裸字符串 */
    private record JsapiServiceExtensionBridge(
            String appId, String timeStamp, String nonceStr, String packageValue, String signType,
            String paySign) {
    }
}
