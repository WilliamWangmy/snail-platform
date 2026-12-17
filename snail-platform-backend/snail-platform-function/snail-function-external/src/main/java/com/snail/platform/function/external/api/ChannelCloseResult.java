package com.snail.platform.function.external.api;

/**
 * 职责:渠道关单统一结果——渠道业务失败/超时由客户端抛 ExternalCallException,由调用方保持待支付。
 *
 * @param closed        本次关单成功或渠道已关闭
 * @param alreadyClosed 渠道侧此前已关闭
 * @param notExist      渠道侧无此订单
 * @param paid          渠道返回已支付(不盲目关闭)
 * @param rawStatus     渠道原始状态/错误码摘要
 */
public record ChannelCloseResult(boolean closed, boolean alreadyClosed, boolean notExist, boolean paid,
                                 String rawStatus) {

    /** 本次关单成功 */
    public static ChannelCloseResult closed(String rawStatus) {
        return new ChannelCloseResult(true, false, false, false, rawStatus);
    }

    /** 渠道侧已关闭/无单,均视为不可再支付 */
    public static ChannelCloseResult alreadyClosed(String rawStatus) {
        return new ChannelCloseResult(true, true, false, false, rawStatus);
    }

    /** 渠道侧无此订单 */
    public static ChannelCloseResult notExist(String rawStatus) {
        return new ChannelCloseResult(true, false, true, false, rawStatus);
    }

    /** 渠道侧返回已支付 */
    public static ChannelCloseResult paid(String rawStatus) {
        return new ChannelCloseResult(false, false, false, true, rawStatus);
    }
}
