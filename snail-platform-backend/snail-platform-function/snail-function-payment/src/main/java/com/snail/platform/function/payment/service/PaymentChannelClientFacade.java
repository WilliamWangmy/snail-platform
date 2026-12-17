package com.snail.platform.function.payment.service;

import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.PaymentChannelPort;
import com.snail.platform.function.external.api.WechatMiniappPort;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 职责:支付渠道端口路由——按 channelCode 从各渠道客户端中选出 PaymentChannelPort,
 * 并暴露微信小程序 openid 端口;payment 业务不直接感知支付宝/微信客户端实现。
 * 上游:payment 各服务;下游:external.api 端口实现。
 */
@Component
public class PaymentChannelClientFacade {

    /** 渠道代码 -> 渠道端口实现 */
    private final Map<String, PaymentChannelPort> ports;

    /** 微信小程序 openid 端口 */
    private final WechatMiniappPort wechatMiniappPort;

    /** 按渠道代码聚合支付端口并注入小程序 openid 端口。 */
    public PaymentChannelClientFacade(List<PaymentChannelPort> ports, WechatMiniappPort wechatMiniappPort) {
        Map<String, PaymentChannelPort> byCode = new LinkedHashMap<>();
        for (PaymentChannelPort port : ports) {
            byCode.put(port.channelCode(), port);
        }
        this.ports = Map.copyOf(byCode);
        this.wechatMiniappPort = wechatMiniappPort;
    }

    /**
     * 取指定渠道端口。
     *
     * @param channelCode 渠道代码 ALIPAY/WECHAT
     * @return 渠道端口实现
     */
    public PaymentChannelPort port(String channelCode) {
        PaymentChannelPort port = ports.get(channelCode);
        if (port == null) {
            throw BizException.badRequest("不支持的支付渠道");
        }
        return port;
    }

    /**
     * @return 微信小程序 openid 端口
     */
    public WechatMiniappPort wechatMiniappPort() {
        return wechatMiniappPort;
    }
}
