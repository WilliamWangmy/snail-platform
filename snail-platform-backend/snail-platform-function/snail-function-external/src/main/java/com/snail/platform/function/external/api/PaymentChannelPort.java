package com.snail.platform.function.external.api;

/**
 * 职责:支付渠道统一端口——payment 只依赖本接口,不感知支付宝/微信协议与 SDK。
 * 口径:每个渠道客户端实现本接口并声明 channelCode();payment 按渠道路由。
 * 异常:渠道网络/签名/业务错误统一抛 {@link ExternalCallException},网关不重试。
 */
public interface PaymentChannelPort {

    /**
     * @return 本客户端负责的渠道代码:ALIPAY/WECHAT
     */
    String channelCode();

    /**
     * 渠道下单并返回统一拉起载荷。
     *
     * @param request 统一下单入参(含解密后的渠道凭据)
     * @return 载荷类型与对应字段
     * @throws ExternalCallException 渠道业务/网络/签名失败
     */
    ChannelCreateResult createPayment(ChannelCreateRequest request);

    /**
     * 主动查单。
     *
     * @param request 渠道查单入参
     * @return 统一查询结果
     * @throws ExternalCallException 网络/系统错误
     */
    ChannelResult queryPayment(ChannelQueryRequest request);

    /**
     * 关单。
     *
     * @param request 渠道关单入参
     * @return 统一关单结果
     * @throws ExternalCallException 渠道业务/网络失败
     */
    ChannelCloseResult closePayment(ChannelCloseRequest request);

    /**
     * 异步通知验签解密并解析为统一通知数据。
     * 支付宝验签失败/notify_id 缺失、微信验签解密失败/外层 JSON 损坏/外层 id 为空均抛异常。
     *
     * @param request 原始通知请求与凭据
     * @return 统一通知数据
     * @throws ExternalCallException 验签/解密/解析失败
     */
    ChannelNotification parseNotification(ChannelNotifyRequest request);
}
