package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.dto.ChannelConfigSaveRequest;
import com.snail.platform.function.payment.dto.ChannelConfigVO;
import com.snail.platform.function.payment.entity.PayChannelConfig;
import com.snail.platform.function.payment.mapper.PayChannelConfigMapper;
import com.snail.platform.function.payment.support.PaymentSecretCipher;
import com.snail.platform.function.payment.support.PaymentTableInfoTestSupport;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 职责:渠道配置服务单测——环境归一化、密钥留空保留/重填覆盖、upsert 版本递增与按端/脱敏矩阵。
 */
class PaymentChannelConfigServiceTest {

    private static final String VALID_PRIVATE_KEY = generateKey(true);
    private static final String VALID_PUBLIC_KEY = generateKey(false);

    private PayChannelConfigMapper configMapper;
    private PaymentSecretCipher secretCipher;
    private PaymentChannelConfigService service;

    /** 生成校验用 RSA 密钥(Base64 原文,仅用于格式校验测试)。 */
    private static String generateKey(boolean privateKey) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            return Base64.getEncoder().encodeToString(
                    (privateKey ? pair.getPrivate() : pair.getPublic()).getEncoded());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @BeforeEach
    void setUp() {
        PaymentTableInfoTestSupport.init(PayChannelConfig.class);
        configMapper = mock(PayChannelConfigMapper.class);
        secretCipher = mock(PaymentSecretCipher.class);
        SnailPaymentProperties properties = new SnailPaymentProperties();
        properties.setCallbackBaseUrl("https://pay.example.com");
        service = new PaymentChannelConfigService(configMapper, secretCipher, properties);
    }

    @Test
    void normalizeEnvironmentShouldTrimUpperAndRejectIllegal() {
        assertEquals("PROD", PaymentChannelConfigService.normalizeEnvironment("ALIPAY", " prod "));
        assertEquals("SANDBOX", PaymentChannelConfigService.normalizeEnvironment("ALIPAY", "sandbox"));
        assertEquals("TEST", PaymentChannelConfigService.normalizeEnvironment("WECHAT", " test "));
        assertThrows(BizException.class,
                () -> PaymentChannelConfigService.normalizeEnvironment("ALIPAY", "TEST"));
        assertThrows(BizException.class,
                () -> PaymentChannelConfigService.normalizeEnvironment("WECHAT", "SANDBOX"));
    }

    @Test
    void saveShouldInsertNewConfigWithNormalizedEnvironment() {
        when(configMapper.selectOne(any())).thenReturn(null);
        when(secretCipher.encrypt(anyString(), eq("ALIPAY"), anyString())).thenReturn("enc:mock");
        ChannelConfigSaveRequest request = new ChannelConfigSaveRequest(" sandbox ", true,
                "h5-app", null, "app-app", "seller-1", null, null,
                " " + VALID_PRIVATE_KEY + " ", VALID_PUBLIC_KEY, null, null, null);
        ChannelConfigVO vo = service.save("alipay", request);
        ArgumentCaptor<PayChannelConfig> captor = ArgumentCaptor.forClass(PayChannelConfig.class);
        verify(configMapper).insert(captor.capture());
        PayChannelConfig saved = captor.getValue();
        assertEquals("ALIPAY", saved.getChannelCode());
        assertEquals("SANDBOX", saved.getEnvironment());
        assertEquals(1, saved.getEnabled());
        assertEquals(1, saved.getConfigVersion());
        assertEquals("h5-app", saved.getAppIdH5());
        assertEquals("enc:mock", saved.getMerchantPrivateKeyCiphertext());
        assertEquals("enc:mock", saved.getPlatformPublicKeyCiphertext());
        assertEquals("支付宝", vo.channelName());
        assertTrue(vo.perEndReady().get("H5"));
        assertTrue(vo.perEndReady().get("APP"));
        assertFalse(vo.perEndReady().get("MINIAPP"));
        assertEquals("https://pay.example.com/api/system/payment/callback/alipay", vo.notifyUrl());
    }

    @Test
    void saveShouldKeepSecretsWhenBlankAndBumpVersion() {
        PayChannelConfig existing = new PayChannelConfig();
        existing.setId(10L);
        existing.setChannelCode("ALIPAY");
        existing.setEnvironment("SANDBOX");
        existing.setEnabled(1);
        existing.setConfigVersion(2);
        existing.setAppIdH5("h5-old");
        existing.setMerchantPrivateKeyCiphertext("enc:old-private");
        existing.setPlatformPublicKeyCiphertext("enc:old-public");
        when(configMapper.selectOne(any())).thenReturn(existing);
        ChannelConfigSaveRequest request = new ChannelConfigSaveRequest(" prod ", false,
                "h5-new", null, null, "seller", null, null,
                "", null, null, null, null);
        ChannelConfigVO vo = service.save("ALIPAY", request);
        assertEquals("PROD", existing.getEnvironment());
        assertEquals(0, existing.getEnabled());
        assertEquals("h5-new", existing.getAppIdH5());
        assertEquals("enc:old-private", existing.getMerchantPrivateKeyCiphertext());
        assertEquals("enc:old-public", existing.getPlatformPublicKeyCiphertext());
        assertEquals(3, existing.getConfigVersion());
        verify(secretCipher, never()).encrypt(anyString(), anyString(), anyString());
        verify(configMapper, never()).insert(any(PayChannelConfig.class));
        verify(configMapper).update(any(PayChannelConfig.class), any());
        assertEquals("PROD", vo.environment());
        assertEquals(3, vo.configVersion());
    }

    @Test
    void listShouldReturnTwoChannelsWithReadinessMatrix() {
        PayChannelConfig alipay = new PayChannelConfig();
        alipay.setChannelCode("ALIPAY");
        alipay.setEnvironment("SANDBOX");
        alipay.setEnabled(1);
        alipay.setAppIdH5("a-h5");
        alipay.setMerchantPrivateKeyCiphertext("enc:p");
        alipay.setPlatformPublicKeyCiphertext("enc:u");
        alipay.setConfigVersion(2);
        PayChannelConfig wechat = new PayChannelConfig();
        wechat.setChannelCode("WECHAT");
        wechat.setEnvironment("TEST");
        wechat.setEnabled(0);
        wechat.setAppIdH5("w-h5");
        wechat.setAppIdMiniapp("w-mini");
        wechat.setMerchantId("mch");
        wechat.setMerchantCertSerial("serial");
        wechat.setPlatformPublicKeyId("PUB_KEY_ID_1");
        wechat.setMerchantPrivateKeyCiphertext("enc:p");
        wechat.setPlatformPublicKeyCiphertext("enc:u");
        wechat.setApiV3KeyCiphertext("enc:k");
        wechat.setMiniappAppSecretCiphertext("enc:s");
        when(configMapper.selectList(any())).thenReturn(List.of(wechat, alipay));
        when(configMapper.selectOne(any())).thenReturn(alipay, wechat, alipay, wechat);
        List<ChannelConfigVO> list = service.list();
        assertEquals(2, list.size());
        ChannelConfigVO alipayVO = list.get(0);
        ChannelConfigVO wechatVO = list.get(1);
        assertEquals("ALIPAY", alipayVO.channelCode());
        assertTrue(alipayVO.perEndReady().get("H5"));
        assertTrue(alipayVO.secretConfigured().get("alipayPublicKey"));
        assertFalse(alipayVO.secretConfigured().get("wechatPublicKey"));
        assertEquals("WECHAT", wechatVO.channelCode());
        assertTrue(wechatVO.perEndReady().get("H5"));
        assertTrue(wechatVO.perEndReady().get("MINIAPP"));
        assertFalse(wechatVO.perEndReady().get("APP"));
        assertTrue(wechatVO.secretConfigured().get("wechatPublicKey"));
        assertTrue(service.isChannelAvailable("ALIPAY", "H5"));
        assertFalse(service.isChannelAvailable("WECHAT", "H5"));
        assertNotNull(service.availableChannels("H5"));
    }

    @Test
    void saveShouldRejectInvalidKeyFormat() {
        when(configMapper.selectOne(any())).thenReturn(null);
        ChannelConfigSaveRequest request = new ChannelConfigSaveRequest("SANDBOX", true,
                "h5", null, null, null, null, null, "not-a-key", null, null, null, null);
        assertThrows(BizException.class, () -> service.save("ALIPAY", request));
        assertNull(request.alipayPublicKey());
    }
}
