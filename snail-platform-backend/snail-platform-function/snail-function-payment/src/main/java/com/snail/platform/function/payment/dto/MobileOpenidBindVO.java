package com.snail.platform.function.payment.dto;

/**
 * 职责:绑定微信小程序 openid 出参——只返回绑定结果与 appId,不返回 openid / session_key。
 *
 * @param bound 是否绑定成功
 * @param appId 当前小程序 appId
 */
public record MobileOpenidBindVO(boolean bound, String appId) {
}
