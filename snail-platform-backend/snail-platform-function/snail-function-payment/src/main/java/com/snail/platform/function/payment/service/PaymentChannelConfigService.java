package com.snail.platform.function.payment.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.dto.ChannelConfigSaveRequest;
import com.snail.platform.function.payment.dto.ChannelConfigVO;
import com.snail.platform.function.payment.entity.PayChannelConfig;
import com.snail.platform.function.payment.mapper.PayChannelConfigMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentSecretCipher;
import com.snail.platform.function.payment.support.PaymentSupport;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:支付渠道配置服务——单渠道配置读写、字段/密钥格式校验、按端参数完整矩阵 perEndReady、
 * 密钥留空保留/重填覆盖、脱敏 VO、配置版本递增与 PUT 幂等 upsert;调用边界按需解密渠道凭据。
 * 安全口径:密钥仅密文落库,接口只返回 configured 布尔,解密只在调用边界内存使用且不缓存。
 * 上游:PaymentChannelConfigController 与支付各服务;下游:pay_channel_config、PaymentSecretCipher。
 */
@Service
public class PaymentChannelConfigService {

    /** 密文字段 AAD 逻辑名:商户私钥 */
    private static final String FIELD_MERCHANT_PRIVATE_KEY = "merchantPrivateKey";

    /** 密文字段 AAD 逻辑名:平台公钥(支付宝公钥/微信支付公钥) */
    private static final String FIELD_PLATFORM_PUBLIC_KEY = "platformPublicKey";

    /** 密文字段 AAD 逻辑名:微信 APIv3 密钥 */
    private static final String FIELD_API_V3_KEY = "apiV3Key";

    /** 密文字段 AAD 逻辑名:小程序 appSecret */
    private static final String FIELD_MINIAPP_APP_SECRET = "miniappAppSecret";

    /** 配置读写 */
    private final PayChannelConfigMapper configMapper;

    /** 凭据加解密 */
    private final PaymentSecretCipher secretCipher;

    /** 支付配置单点 */
    private final SnailPaymentProperties properties;

    /** 注入配置读写、密文加解密与支付配置。 */
    public PaymentChannelConfigService(PayChannelConfigMapper configMapper, PaymentSecretCipher secretCipher,
                                       SnailPaymentProperties properties) {
        this.configMapper = configMapper;
        this.secretCipher = secretCipher;
        this.properties = properties;
    }

    /** 查询两渠道配置(GET 恒返回 ALIPAY/WECHAT 两行;缺失行按默认配置占位) */
    public List<ChannelConfigVO> list() {
        Map<String, PayChannelConfig> rows = new LinkedHashMap<>();
        for (PayChannelConfig row : configMapper.selectList(null)) {
            rows.put(row.getChannelCode(), row);
        }
        return List.of(toVO(rows.get(PaymentConstants.CHANNEL_ALIPAY), PaymentConstants.CHANNEL_ALIPAY),
                toVO(rows.get(PaymentConstants.CHANNEL_WECHAT), PaymentConstants.CHANNEL_WECHAT));
    }

    /**
     * 保存/修改/启停/切换渠道配置:按 channel_code 幂等更新并递增 config_version,行缺失则 upsert。
     *
     * @param channelCode 渠道代码(ALIPAY/WECHAT)
     * @param request     保存入参;密钥字段空表示保留已存密文
     * @return 更新后的脱敏配置 VO
     */
    @Transactional
    public ChannelConfigVO save(String channelCode, ChannelConfigSaveRequest request) {
        String channel = normalizeChannel(channelCode);
        String environment = normalizeEnvironment(channel, request.environment());
        validateNonSecretFields(request);
        validateSecretFields(channel, request);

        PayChannelConfig existing = findByCode(channel);
        PayChannelConfig config = existing == null ? new PayChannelConfig() : existing;
        config.setChannelCode(channel);
        config.setEnvironment(environment);
        config.setEnabled(Boolean.TRUE.equals(request.enabled()) ? 1 : 0);
        config.setAppIdH5(PaymentSupport.trimToNull(request.appIdH5()));
        config.setAppIdMiniapp(PaymentSupport.trimToNull(request.appIdMiniapp()));
        config.setAppIdApp(PaymentSupport.trimToNull(request.appIdApp()));
        config.setMerchantId(PaymentSupport.trimToNull(request.merchantId()));
        config.setPlatformPublicKeyId(PaymentSupport.trimToNull(request.wechatPublicKeyId()));
        config.setMerchantCertSerial(PaymentSupport.trimToNull(request.merchantCertSerial()));
        // 密钥留空保留已有密文,非空整项加密覆盖
        applySecret(request.merchantPrivateKey(), channel, FIELD_MERCHANT_PRIVATE_KEY,
                config::setMerchantPrivateKeyCiphertext);
        if (PaymentConstants.CHANNEL_ALIPAY.equals(channel)) {
            applySecret(request.alipayPublicKey(), channel, FIELD_PLATFORM_PUBLIC_KEY,
                    config::setPlatformPublicKeyCiphertext);
        } else {
            applySecret(request.wechatPublicKey(), channel, FIELD_PLATFORM_PUBLIC_KEY,
                    config::setPlatformPublicKeyCiphertext);
            applySecret(request.apiV3Key(), channel, FIELD_API_V3_KEY, config::setApiV3KeyCiphertext);
            applySecret(request.miniappAppSecret(), channel, FIELD_MINIAPP_APP_SECRET,
                config::setMiniappAppSecretCiphertext);
        }
        if (existing == null) {
            config.setConfigVersion(1);
            try {
                configMapper.insert(config);
            } catch (DuplicateKeyException e) {
                // 并发首次保存/upsert 撞唯一键:回读后按更新路径重试
                PayChannelConfig concurrent = findByCode(channel);
                if (concurrent == null) {
                    throw BizException.badRequest("渠道配置保存冲突，请重试");
                }
                config.setId(concurrent.getId());
                config.setConfigVersion(nextVersion(concurrent));
                updateConfig(config);
            }
        } else {
            config.setConfigVersion(nextVersion(existing));
            updateConfig(config);
        }
        return toVO(config, channel);
    }

    /**
     * 按渠道代码加载凭据(仅调用边界按需解密);字段可空由渠道客户端按端校验完整性。
     *
     * @param channelCode 渠道代码
     * @return 解密后的不可变凭据对象
     */
    public ChannelCredential requireCredential(String channelCode) {
        PayChannelConfig config = requireRow(channelCode);
        return new ChannelCredential(config.getChannelCode(), config.getEnvironment(),
                config.getAppIdH5(), config.getAppIdMiniapp(), config.getAppIdApp(),
                config.getMerchantId(), config.getMerchantCertSerial(), config.getPlatformPublicKeyId(),
                secretCipher.decrypt(config.getMerchantPrivateKeyCiphertext(), config.getChannelCode(),
                        FIELD_MERCHANT_PRIVATE_KEY),
                secretCipher.decrypt(config.getPlatformPublicKeyCiphertext(), config.getChannelCode(),
                        FIELD_PLATFORM_PUBLIC_KEY),
                secretCipher.decrypt(config.getApiV3KeyCiphertext(), config.getChannelCode(),
                        FIELD_API_V3_KEY),
                secretCipher.decrypt(config.getMiniappAppSecretCiphertext(), config.getChannelCode(),
                        FIELD_MINIAPP_APP_SECRET));
    }

    /**
     * 渠道某端是否可发起支付:配置存在、启用且该端参数完整。
     *
     * @param channelCode 渠道代码
     * @param terminal    端形态 H5/MINIAPP/APP
     * @return 可用即 true
     */
    public boolean isChannelAvailable(String channelCode, String terminal) {
        if (!PaymentConstants.TERMINAL_H5.equals(terminal)
                && !PaymentConstants.TERMINAL_MINIAPP.equals(terminal)
                && !PaymentConstants.TERMINAL_APP.equals(terminal)) {
            return false;
        }
        PayChannelConfig config = findByCode(normalizeChannel(channelCode));
        if (config == null || !Objects.equals(config.getEnabled(), 1)) {
            return false;
        }
        return perEndReady(config).getOrDefault(terminal, false);
    }

    /**
     * 当前端可用渠道列表(H5 双渠道;MINIAPP 仅 WECHAT;APP 双渠道),按配置启用与参数完整度过滤。
     *
     * @param terminal 端形态
     * @return 可用渠道项(渠道代码 + 名称)
     */
    public List<com.snail.platform.function.payment.dto.AvailableChannelVO> availableChannels(String terminal) {
        java.util.ArrayList<com.snail.platform.function.payment.dto.AvailableChannelVO> result = new java.util.ArrayList<>();
        if (!PaymentConstants.TERMINAL_MINIAPP.equals(terminal)
                && !PaymentConstants.TERMINAL_H5.equals(terminal)
                && !PaymentConstants.TERMINAL_APP.equals(terminal)) {
            return List.of();
        }
        if (isChannelAvailable(PaymentConstants.CHANNEL_ALIPAY, terminal)) {
            result.add(new com.snail.platform.function.payment.dto.AvailableChannelVO(
                    PaymentConstants.CHANNEL_ALIPAY, channelName(PaymentConstants.CHANNEL_ALIPAY)));
        }
        if (isChannelAvailable(PaymentConstants.CHANNEL_WECHAT, terminal)) {
            result.add(new com.snail.platform.function.payment.dto.AvailableChannelVO(
                    PaymentConstants.CHANNEL_WECHAT, channelName(PaymentConstants.CHANNEL_WECHAT)));
        }
        return result;
    }

    /**
     * 渠道回调公网地址(只读展示与下单 notify_url 同源):callback-base-url + /api/system/payment/callback/{channel}。
     *
     * @param channelCode 渠道代码
     * @return 回调地址
     */
    public String notifyUrlOf(String channelCode) {
        return properties.getCallbackBaseUrl() + "/api/system/payment/callback/"
                + normalizeChannel(channelCode).toLowerCase(java.util.Locale.ROOT);
    }

    /** 渠道配置行查询(忽略租户,平台级表) */
    public PayChannelConfig findByCode(String channelCode) {
        return configMapper.selectOne(Wrappers.<PayChannelConfig>lambdaQuery()
                .eq(PayChannelConfig::getChannelCode, channelCode));
    }

    /** 渠道中文名 */
    public static String channelName(String channelCode) {
        return PaymentConstants.CHANNEL_ALIPAY.equals(channelCode) ? "支付宝" : "微信支付";
    }

    /** 校验并归一渠道代码白名单 */
    public static String normalizeChannel(String channelCode) {
        String channel = channelCode == null ? "" : channelCode.trim().toUpperCase(java.util.Locale.ROOT);
        if (!PaymentConstants.CHANNEL_ALIPAY.equals(channel)
                && !PaymentConstants.CHANNEL_WECHAT.equals(channel)) {
            throw BizException.badRequest("不支持的支付渠道");
        }
        return channel;
    }

    /**
     * 校验并归一环境枚举:去空白转大写后校验渠道白名单,返回值用于落库,防止小写/空白变形绕过路由判断。
     *
     * @param channel     归一渠道代码
     * @param environment 请求环境
     * @return 规范化环境值 SANDBOX/PROD/TEST
     */
    static String normalizeEnvironment(String channel, String environment) {
        String env = environment == null ? "" : environment.trim().toUpperCase(java.util.Locale.ROOT);
        boolean valid = PaymentConstants.CHANNEL_ALIPAY.equals(channel)
                ? PaymentConstants.ENV_SANDBOX.equals(env) || PaymentConstants.ENV_PROD.equals(env)
                : PaymentConstants.ENV_PROD.equals(env) || PaymentConstants.ENV_TEST.equals(env);
        if (!valid) {
            throw BizException.badRequest(PaymentConstants.CHANNEL_ALIPAY.equals(channel)
                    ? "支付宝环境仅支持 SANDBOX/PROD" : "微信环境仅支持 PROD/TEST");
        }
        return env;
    }

    /** 校验非密字段长度与格式 */
    private static void validateNonSecretFields(ChannelConfigSaveRequest request) {
        maxLength(request.appIdH5(), 64, "H5 appId");
        maxLength(request.appIdMiniapp(), 64, "小程序 appId");
        maxLength(request.appIdApp(), 64, "App appId");
        maxLength(request.merchantId(), 64, "商户号");
        maxLength(request.merchantCertSerial(), 128, "商户证书序列号");
        maxLength(request.wechatPublicKeyId(), 128, "微信支付公钥 ID");
        if (request.wechatPublicKeyId() != null && !request.wechatPublicKeyId().isBlank()
                && !request.wechatPublicKeyId().trim().startsWith("PUB_KEY_ID_")) {
            throw BizException.badRequest("微信支付公钥 ID 须以 PUB_KEY_ID_ 开头");
        }
    }

    /** 校验密钥格式(非空时):RSA 密钥可解析、APIv3 密钥 32 字节 */
    private void validateSecretFields(String channel, ChannelConfigSaveRequest request) {
        if (isNotEmpty(request.merchantPrivateKey())) {
            validatePrivateKey(request.merchantPrivateKey(), "商户私钥");
        }
        if (PaymentConstants.CHANNEL_ALIPAY.equals(channel)) {
            if (isNotEmpty(request.alipayPublicKey())) {
                validatePublicKey(request.alipayPublicKey(), "支付宝公钥");
            }
        } else {
            if (isNotEmpty(request.wechatPublicKey())) {
                validatePublicKey(request.wechatPublicKey(), "微信支付公钥");
            }
            if (isNotEmpty(request.apiV3Key())) {
                int bytes = request.apiV3Key().trim().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                if (bytes != 32) {
                    throw BizException.badRequest("APIv3 密钥必须为 32 字节");
                }
            }
        }
    }

    /** 加密新密钥并写入目标密文列;空值保留原值 */
    private void applySecret(String plaintext, String channel, String fieldName, Consumer<String> setter) {
        if (isNotEmpty(plaintext)) {
            setter.accept(secretCipher.encrypt(plaintext.trim(), channel, fieldName));
        }
    }

    /** 更新配置:逐列显式 set 以支持清空非密字段 */
    private void updateConfig(PayChannelConfig config) {
        configMapper.update(new PayChannelConfig(), Wrappers.<PayChannelConfig>lambdaUpdate()
                .set(PayChannelConfig::getEnvironment, config.getEnvironment())
                .set(PayChannelConfig::getEnabled, config.getEnabled())
                .set(PayChannelConfig::getAppIdH5, config.getAppIdH5())
                .set(PayChannelConfig::getAppIdMiniapp, config.getAppIdMiniapp())
                .set(PayChannelConfig::getAppIdApp, config.getAppIdApp())
                .set(PayChannelConfig::getMerchantId, config.getMerchantId())
                .set(PayChannelConfig::getPlatformPublicKeyId, config.getPlatformPublicKeyId())
                .set(PayChannelConfig::getMerchantCertSerial, config.getMerchantCertSerial())
                .set(PayChannelConfig::getMerchantPrivateKeyCiphertext, config.getMerchantPrivateKeyCiphertext())
                .set(PayChannelConfig::getPlatformPublicKeyCiphertext, config.getPlatformPublicKeyCiphertext())
                .set(PayChannelConfig::getApiV3KeyCiphertext, config.getApiV3KeyCiphertext())
                .set(PayChannelConfig::getMiniappAppSecretCiphertext, config.getMiniappAppSecretCiphertext())
                .set(PayChannelConfig::getConfigVersion, config.getConfigVersion())
                .eq(PayChannelConfig::getId, config.getId()));
    }

    /** 读取配置行,缺失抛配置错误 */
    private PayChannelConfig requireRow(String channelCode) {
        PayChannelConfig config = findByCode(normalizeChannel(channelCode));
        if (config == null) {
            throw BizException.badRequest("渠道配置不存在，请先在管理端保存配置");
        }
        return config;
    }

    /** 实体/缺省占位转脱敏 VO */
    private ChannelConfigVO toVO(PayChannelConfig config, String channelCode) {
        PayChannelConfig row = config == null ? defaultConfig(channelCode) : config;
        Map<String, Boolean> secretConfigured = new LinkedHashMap<>();
        secretConfigured.put("merchantPrivateKey", isNotEmpty(row.getMerchantPrivateKeyCiphertext()));
        secretConfigured.put("alipayPublicKey", PaymentConstants.CHANNEL_ALIPAY.equals(channelCode)
                && isNotEmpty(row.getPlatformPublicKeyCiphertext()));
        secretConfigured.put("wechatPublicKey", PaymentConstants.CHANNEL_WECHAT.equals(channelCode)
                && isNotEmpty(row.getPlatformPublicKeyCiphertext()));
        secretConfigured.put("apiV3Key", isNotEmpty(row.getApiV3KeyCiphertext()));
        secretConfigured.put("miniappAppSecret", isNotEmpty(row.getMiniappAppSecretCiphertext()));
        int version = row.getConfigVersion() == null ? 1 : row.getConfigVersion();
        return new ChannelConfigVO(row.getChannelCode(), channelName(channelCode), row.getEnvironment(),
                Objects.equals(row.getEnabled(), 1), row.getAppIdH5(), row.getAppIdMiniapp(), row.getAppIdApp(),
                row.getMerchantId(), row.getMerchantCertSerial(), row.getPlatformPublicKeyId(),
                secretConfigured, perEndReady(row), notifyUrlOf(channelCode), version);
    }

    /** 未持久化行的默认占位(V7 已预置两行,此分支仅防配置表被手工清空) */
    private static PayChannelConfig defaultConfig(String channelCode) {
        PayChannelConfig config = new PayChannelConfig();
        config.setChannelCode(channelCode);
        config.setEnvironment(PaymentConstants.CHANNEL_ALIPAY.equals(channelCode)
                ? PaymentConstants.ENV_SANDBOX : PaymentConstants.ENV_TEST);
        config.setEnabled(0);
        config.setConfigVersion(1);
        return config;
    }

    /** 计算按端参数完整可用矩阵:H5/MINIAPP/APP */
    private static Map<String, Boolean> perEndReady(PayChannelConfig row) {
        boolean hasPrivateKey = isNotEmpty(row.getMerchantPrivateKeyCiphertext());
        boolean hasPublicKey = isNotEmpty(row.getPlatformPublicKeyCiphertext());
        boolean h5;
        boolean miniapp;
        boolean app;
        if (PaymentConstants.CHANNEL_ALIPAY.equals(row.getChannelCode())) {
            h5 = isNotEmpty(row.getAppIdH5()) && hasPrivateKey && hasPublicKey;
            app = isNotEmpty(row.getAppIdApp()) && hasPrivateKey && hasPublicKey;
            miniapp = false;
        } else {
            boolean base = isNotEmpty(row.getMerchantId()) && isNotEmpty(row.getMerchantCertSerial())
                    && isNotEmpty(row.getPlatformPublicKeyId()) && hasPrivateKey && hasPublicKey
                    && isNotEmpty(row.getApiV3KeyCiphertext());
            h5 = base && isNotEmpty(row.getAppIdH5());
            app = base && isNotEmpty(row.getAppIdApp());
            miniapp = base && isNotEmpty(row.getAppIdMiniapp())
                    && isNotEmpty(row.getMiniappAppSecretCiphertext());
        }
        Map<String, Boolean> ready = new LinkedHashMap<>();
        ready.put(PaymentConstants.TERMINAL_H5, h5);
        ready.put(PaymentConstants.TERMINAL_MINIAPP, miniapp);
        ready.put(PaymentConstants.TERMINAL_APP, app);
        return ready;
    }

    /** 配置版本递增 */
    private static int nextVersion(PayChannelConfig existing) {
        int current = existing.getConfigVersion() == null ? 1 : existing.getConfigVersion();
        return current + 1;
    }

    /** RSA 私钥可解析校验:去 PEM 头后按 PKCS8 解析,失败抛 400(不泄露密钥内容) */
    private static void validatePrivateKey(String key, String label) {
        try {
            String base64 = key.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s+", "");
            KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            throw BizException.badRequest(label + "格式不正确，需为 RSA PKCS8 私钥");
        }
    }

    /** RSA 公钥可解析校验:去 PEM 头后按 X.509 解析,失败抛 400 */
    private static void validatePublicKey(String key, String label) {
        try {
            String base64 = key.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s+", "");
            KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (Exception e) {
            throw BizException.badRequest(label + "格式不正确，需为 RSA 公钥");
        }
    }

    /** 校验字段长度上限,超长按 400 拒绝。 */
    private static void maxLength(String value, int max, String label) {
        if (value != null && value.trim().length() > max) {
            throw BizException.badRequest(label + "长度不能超过 " + max);
        }
    }

    /** 判断字符串是否非空(非 null 且非空白)。 */
    private static boolean isNotEmpty(String value) {
        return value != null && !value.isBlank();
    }
}
