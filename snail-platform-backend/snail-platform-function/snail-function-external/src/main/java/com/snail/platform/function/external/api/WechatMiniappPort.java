package com.snail.platform.function.external.api;

/**
 * 职责:微信小程序登录凭证校验端口——payment 用 code 换取 openid,不接触 session_key。
 * 口径:appSecret 由调用方传入,不进快照/日志;失败统一抛 ExternalCallException(vendor="wx-miniapp")。
 */
public interface WechatMiniappPort {

    /**
     * 调微信 jscode2session 用临时 code 换取 openid;只返回 openid,不返回/不存储 session_key。
     *
     * @param appId     小程序 appid
     * @param appSecret 小程序 appSecret
     * @param code      uni.login 临时凭证
     * @return openid(非空)
     * @throws ExternalCallException 微信接口失败或 code 无效
     */
    String exchangeOpenid(String appId, String appSecret, String code);
}
