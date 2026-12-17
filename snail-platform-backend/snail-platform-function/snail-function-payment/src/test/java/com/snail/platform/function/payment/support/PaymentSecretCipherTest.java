package com.snail.platform.function.payment.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * 职责:支付主密钥加解密单测——AES-256-GCM 往返、随机 IV、AAD 绑定与启动期密钥校验。
 */
class PaymentSecretCipherTest {

    private static final String VALID_KEY = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    private static PaymentSecretCipher cipher(String key, String... profiles) {
        SnailPaymentProperties properties = new SnailPaymentProperties();
        properties.setSecretKey(key);
        MockEnvironment environment = new MockEnvironment();
        if (profiles.length > 0) {
            environment.setActiveProfiles(profiles);
        }
        return new PaymentSecretCipher(properties, environment);
    }

    @Test
    void encryptDecryptRoundTripWithRandomIv() {
        PaymentSecretCipher cipher = cipher(VALID_KEY, "dev");
        String first = cipher.encrypt("private-key-plain", "ALIPAY", "merchantPrivateKey");
        String second = cipher.encrypt("private-key-plain", "ALIPAY", "merchantPrivateKey");
        assertTrue(first.startsWith("enc:v1:"));
        assertNotEquals(first, second);
        assertEquals("private-key-plain", cipher.decrypt(first, "ALIPAY", "merchantPrivateKey"));
    }

    @Test
    void decryptShouldRejectWrongAadOrTamperedCiphertext() {
        PaymentSecretCipher cipher = cipher(VALID_KEY, "dev");
        String encrypted = cipher.encrypt("secret", "WECHAT", "apiV3Key");
        assertThrows(BizException.class, () -> cipher.decrypt(encrypted, "WECHAT", "miniappAppSecret"));
        assertThrows(BizException.class, () -> cipher.decrypt("bad-format", "WECHAT", "apiV3Key"));
        String tampered = encrypted.substring(0, encrypted.length() - 4) + "AAAA";
        assertThrows(BizException.class, () -> cipher.decrypt(tampered, "WECHAT", "apiV3Key"));
    }

    @Test
    void startupShouldRejectMissingShortOrDevPlaceholderKey() {
        assertThrows(IllegalStateException.class, () -> cipher("", "dev"));
        assertThrows(IllegalStateException.class, () -> cipher("not-base64", "dev"));
        assertThrows(IllegalStateException.class,
                () -> cipher(Base64.getEncoder().encodeToString("short".getBytes(StandardCharsets.UTF_8)), "dev"));
        assertThrows(IllegalStateException.class, () -> cipher(PaymentSecretCipher.DEV_PLACEHOLDER, "prod"));
        // dev 占位在 dev 允许启动
        cipher(PaymentSecretCipher.DEV_PLACEHOLDER, "dev");
    }
}
