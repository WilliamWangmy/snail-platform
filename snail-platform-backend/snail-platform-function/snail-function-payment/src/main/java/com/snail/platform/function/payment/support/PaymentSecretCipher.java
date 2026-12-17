package com.snail.platform.function.payment.support;

import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 职责:支付渠道凭据加解密单点——AES-256-GCM + 随机 12 字节 IV,密文格式 enc:v1:Base64(iv||ct||tag)。
 * 安全口径:AAD 绑定 channelCode:fieldName 防密文/字段串用;主密钥只从配置/环境变量加载,
 * 启动时校验 Base64 32 字节、生产 profile 拒绝 dev 占位;解密失败只抛通用业务错误,不泄露密文/明文。
 * 上游:SnailPaymentProperties;下游:PaymentChannelConfigService 调用边界。
 */
@Component
public class PaymentSecretCipher {

    /** 密文格式前缀 */
    private static final String PREFIX = "enc:v1:";

    /** AES-GCM 随机 IV 长度:12 字节(96-bit) */
    private static final int IV_BYTES = 12;

    /** GCM 认证标签长度:128 bit */
    private static final int TAG_BITS = 128;

    /** dev 占位主密钥:与 application-dev.yml 对齐,生产 profile 命中即拒绝启动 */
    static final String DEV_PLACEHOLDER = "c25haWwtcGF5bWVudC1kZXYtc2VjcmV0LWtleS0wMDE=";

    /** 生产 profile 标识 */
    private static final String PROD_PROFILE = "prod";

    /** 随机数发生器 */
    private final SecureRandom secureRandom = new SecureRandom();

    /** 主密钥(32 字节 AES-256) */
    private final SecretKeySpec key;

    /** 绑定主密钥并在启动期校验长度/Base64 与生产占位禁用。 */
    public PaymentSecretCipher(SnailPaymentProperties properties, Environment environment) {
        String secretKey = properties.getSecretKey();
        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalStateException("snail.payment.secret-key 未配置,拒绝启动");
        }
        if (java.util.Arrays.asList(environment.getActiveProfiles()).contains(PROD_PROFILE)
                && DEV_PLACEHOLDER.equals(secretKey.trim())) {
            throw new IllegalStateException("生产 profile 禁止使用 dev 占位主密钥,请注入 SNAIL_PAYMENT_SECRET_KEY");
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(secretKey.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("snail.payment.secret-key 不是合法 Base64,拒绝启动");
        }
        if (raw.length != 32) {
            throw new IllegalStateException("snail.payment.secret-key 必须 Base64 解码为 32 字节,当前 "
                    + raw.length + " 字节");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    /**
     * 加密凭据字段:输出 enc:v1:Base64(iv(12)||ciphertext||tag(16))。
     *
     * @param plaintext 明文字符串,可空(空返回 null)
     * @param channelCode 渠道代码,参与 AAD 绑定
     * @param fieldName   字段名,参与 AAD 绑定
     * @return 密文字符串
     */
    public String encrypt(String plaintext, String channelCode, String fieldName) {
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD((channelCode + ":" + fieldName).getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("渠道配置加密失败");
        }
    }

    /**
     * 解密凭据字段;格式、AAD 或认证标签不符时按渠道配置不可用拒绝。
     *
     * @param ciphertext  密文字符串,可空(空返回 null)
     * @param channelCode 渠道代码,须与加密时一致
     * @param fieldName   字段名,须与加密时一致
     * @return 明文字符串
     */
    public String decrypt(String ciphertext, String channelCode, String fieldName) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        if (!ciphertext.startsWith(PREFIX)) {
            throw BizException.badRequest("渠道配置密钥格式不正确，请重新保存渠道配置");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(ciphertext.substring(PREFIX.length()));
            if (combined.length <= IV_BYTES + TAG_BITS / 8) {
                throw new IllegalArgumentException("密文长度不合法");
            }
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            byte[] cipherText = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, IV_BYTES, cipherText, 0, cipherText.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD((channelCode + ":" + fieldName).getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw BizException.badRequest("渠道配置密钥不可用，请重新保存渠道配置");
        }
    }
}
