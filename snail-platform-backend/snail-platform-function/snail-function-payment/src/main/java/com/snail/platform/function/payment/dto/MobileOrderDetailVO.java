package com.snail.platform.function.payment.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 职责:移动端订单/收银台详情出参——订单字段 + 当前端可用渠道列表 + 小程序 openid 绑定状态。
 */
public record MobileOrderDetailVO(
        String payNo, // 支付单号
        String bizNo, // 业务单号
        String caller, // 调用方标识
        String title, // 订单标题
        long amountFen, // 金额,单位分
        String amount, // 金额,两位小数元字符串
        String currency, // 币种
        String status, // 状态字符串枚举
        String channelCode, // 成功渠道代码,可空
        String channelTradeNo, // 渠道交易号,可空
        LocalDateTime paidTime, // 支付时间,可空
        LocalDateTime expireTime, // 过期时间
        LocalDateTime createTime, // 创建时间
        List<AvailableChannelVO> availableChannels, // 当前端可用渠道列表
        boolean wxMiniappOpenidBound) { // 小程序 openid 是否已绑定,仅 MINIAPP 有意义
}
