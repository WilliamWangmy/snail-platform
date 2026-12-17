package com.snail.platform.function.external.client;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.external.api.WechatMiniappPort;
import com.snail.platform.function.external.config.SnailExternalProperties;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * 职责:微信小程序登录凭证校验客户端——调用微信 jscode2session 用 code 换 openid。
 * 安全口径:appSecret 仅用于请求查询串,不进请求快照/日志;session_key 不解析、不返回、不落库。
 * 上游:payment 经 WechatMiniappPort 调用;下游:AbstractExternalClient 留痕与微信开放接口。
 */
@Component
public class WechatMiniappClient extends AbstractExternalClient implements WechatMiniappPort {

    /** 微信小程序登录凭证校验端点 */
    private static final String JSCODE2SESSION_URL = "https://api.weixin.qq.com/sns/jscode2session";

    /** 出站超时配置 */
    private final SnailExternalProperties properties;

    /** JDK HttpClient:连接超时按配置固定;请求超时按次设置 */
    private final HttpClient httpClient;

    /** 注入留痕账本与外部超时配置并创建 HTTP 客户端。 */
    public WechatMiniappClient(ExternalCallLedger ledger, SnailExternalProperties properties) {
        super(ledger);
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getPayment().getConnectTimeoutMs()))
                .build();
    }

    @Override
    protected String vendor() {
        return "wx-miniapp";
    }

    @Override
    public String exchangeOpenid(String appId, String appSecret, String code) {
        if (StrUtil.isBlank(appId) || StrUtil.isBlank(appSecret) || StrUtil.isBlank(code)) {
            throw new ExternalCallException("wx-miniapp", "jscode2session", "小程序授权参数缺失");
        }
        return invoke(new ExternalInvocation("jscode2session", "payment", "payment-openid", null,
                        "{\"url\":\"" + JSCODE2SESSION_URL + "\"}"),
                () -> doExchange(appId, appSecret, code));
    }

    /** 请求 code2session 并解析 openid;错误码映射为可展示文案,不返回 session_key */
    private String doExchange(String appId, String appSecret, String code) {
        String url = JSCODE2SESSION_URL
                + "?appid=" + encode(appId)
                + "&secret=" + encode(appSecret)
                + "&js_code=" + encode(code)
                + "&grant_type=authorization_code";
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(properties.getPayment().getRequestTimeoutMs()))
                .GET()
                .build();
        String body;
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ExternalCallException("wx-miniapp", "jscode2session",
                        "微信接口 HTTP " + response.statusCode());
            }
            body = response.body();
        } catch (ExternalCallException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExternalCallException("wx-miniapp", "jscode2session", "微信授权请求被中断");
        } catch (Exception e) {
            throw new ExternalCallException("wx-miniapp", "jscode2session", "微信授权请求失败");
        }
        JSONObject json;
        try {
            json = JSONUtil.parseObj(body);
        } catch (Exception e) {
            throw new ExternalCallException("wx-miniapp", "jscode2session", "微信授权响应不是合法 JSON");
        }
        Integer errcode = json.getInt("errcode");
        if (errcode != null && errcode != 0) {
            throw new ExternalCallException("wx-miniapp", "jscode2session", errorMessage(errcode));
        }
        String openid = StrUtil.trimToNull(json.getStr("openid"));
        if (openid == null) {
            throw new ExternalCallException("wx-miniapp", "jscode2session", "微信授权响应缺少 openid");
        }
        return openid;
    }

    /** 微信错误码到可展示文案的映射,不透出内部细节 */
    private static String errorMessage(int errcode) {
        return switch (errcode) {
            case 40029 -> "code 无效或已过期，请重新授权";
            case 45011, 40226 -> "请求过于频繁，请稍后重试";
            case -1 -> "微信系统繁忙，请稍后重试";
            default -> "微信授权失败，请稍后重试";
        };
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
