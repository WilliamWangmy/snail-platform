package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.snail.platform.framework.core.context.LoginUser;
import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.ChannelCreateRequest;
import com.snail.platform.function.external.api.ChannelCreateResult;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.PaymentChannelPort;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.dto.MobilePayRequest;
import com.snail.platform.function.payment.dto.PaymentLaunchVO;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 职责:移动端支付服务单测——本人归属校验、渠道可用校验、H5 回跳地址(hash 路由)拼接与拉起载荷转换。
 */
class PaymentMobileServiceTest {

    private PayOrderMapper orderMapper;
    private PayOrderChannelMapper channelMapper;
    private PaymentChannelConfigService configService;
    private PaymentChannelClientFacade channelClient;
    private PaymentChannelPort port;
    private PaymentStateService stateService;
    private PaymentOpenidService openidService;
    private SnailPaymentProperties properties;
    private PaymentMobileService service;

    private final ChannelCredential credential = new ChannelCredential("ALIPAY", "SANDBOX", "h5-app",
            null, null, "seller", null, null, "priv", "pub", null, null);

    @BeforeEach
    void setUp() {
        orderMapper = mock(PayOrderMapper.class);
        channelMapper = mock(PayOrderChannelMapper.class);
        configService = mock(PaymentChannelConfigService.class);
        channelClient = mock(PaymentChannelClientFacade.class);
        port = mock(PaymentChannelPort.class);
        stateService = mock(PaymentStateService.class);
        openidService = mock(PaymentOpenidService.class);
        properties = new SnailPaymentProperties();
        properties.setH5ReturnUrl("http://localhost:8003/#/pages/payment/result");
        service = new PaymentMobileService(orderMapper, channelMapper, configService, channelClient,
                stateService, openidService, properties);
        LoginUserContextHolder.set(LoginUser.minimal(11L, 7L, "user", null));
    }

    @AfterEach
    void tearDown() {
        LoginUserContextHolder.clear();
    }

    private PayOrder order(long userId) {
        PayOrder order = new PayOrder();
        order.setId(100L);
        order.setPayNo("PAY1");
        order.setTenantId(7L);
        order.setUserId(userId);
        order.setTitle("测试订单");
        order.setAmount(100L);
        order.setStatus(PaymentConstants.ORDER_STATUS_PENDING);
        order.setExpireTime(LocalDateTime.now().plusMinutes(30));
        return order;
    }

    @Test
    void initiateShouldRejectOtherUserOrderAsNotFound() {
        when(orderMapper.selectOne(any())).thenReturn(order(99L));
        BizException error = assertThrows(BizException.class, () -> service.initiatePayment("PAY1",
                new MobilePayRequest("ALIPAY", "H5"), "1.2.3.4"));
        assertEquals(404, error.getCode());
    }

    @Test
    void initiateShouldRejectUnavailableChannel() {
        when(orderMapper.selectOne(any())).thenReturn(order(11L));
        when(configService.isChannelAvailable("ALIPAY", "H5")).thenReturn(false);
        BizException error = assertThrows(BizException.class, () -> service.initiatePayment("PAY1",
                new MobilePayRequest("ALIPAY", "H5"), "1.2.3.4"));
        assertEquals(400, error.getCode());
    }

    @Test
    void initiateH5ShouldBuildHashReturnUrlAndLaunchPayload() {
        when(orderMapper.selectOne(any())).thenReturn(order(11L));
        when(configService.isChannelAvailable("ALIPAY", "H5")).thenReturn(true);
        when(configService.requireCredential("ALIPAY")).thenReturn(credential);
        when(configService.notifyUrlOf("ALIPAY"))
                .thenReturn("http://localhost:8080/api/system/payment/callback/alipay");
        when(channelMapper.selectOne(any())).thenReturn(null);
        when(channelClient.port("ALIPAY")).thenReturn(port);
        when(port.createPayment(any(ChannelCreateRequest.class)))
                .thenReturn(ChannelCreateResult.h5Redirect("https://pay.example.com/pay"));
        PaymentLaunchVO launch = service.initiatePayment("PAY1", new MobilePayRequest("alipay", "h5"),
                "1.2.3.4");
        assertEquals("ALIPAY", launch.channelCode());
        assertEquals("H5", launch.terminal());
        assertEquals("H5_REDIRECT", launch.payloadType());
        assertEquals("https://pay.example.com/pay", launch.payUrl());
        ArgumentCaptor<ChannelCreateRequest> captor = ArgumentCaptor.forClass(ChannelCreateRequest.class);
        verify(port).createPayment(captor.capture());
        ChannelCreateRequest request = captor.getValue();
        assertEquals("PAY1", request.payNo());
        assertEquals("1.2.3.4", request.clientIp());
        assertEquals("http://localhost:8003/#/pages/payment/result?payNo=PAY1", request.h5ReturnUrl());
        verify(channelMapper).insert(any(PayOrderChannel.class));
    }

    @Test
    void initiateMiniWechatWithoutOpenidShouldBeRejected() {
        when(orderMapper.selectOne(any())).thenReturn(order(11L));
        when(configService.isChannelAvailable("WECHAT", "MINIAPP")).thenReturn(true);
        ChannelCredential wechatCredential = new ChannelCredential("WECHAT", "TEST", null, "mini-app",
                null, "mch", "serial", "PUB_KEY_ID_1", "priv", "pub", "key", "secret");
        when(configService.requireCredential("WECHAT")).thenReturn(wechatCredential);
        when(openidService.openidOf("mini-app", 11L)).thenReturn(null);
        BizException error = assertThrows(BizException.class, () -> service.initiatePayment("PAY1",
                new MobilePayRequest("WECHAT", "MINIAPP"), "1.2.3.4"));
        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("授权绑定"));
        verify(port, never()).createPayment(any());
        verify(channelMapper, never()).insert(any(PayOrderChannel.class));
    }

    @Test
    void detailShouldMaskForeignOrder() {
        when(orderMapper.selectOne(any())).thenReturn(order(99L));
        BizException error = assertThrows(BizException.class, () -> service.detail("PAY1", "H5"));
        assertEquals(404, error.getCode());
        verify(configService, never()).availableChannels(anyString());
    }
}
