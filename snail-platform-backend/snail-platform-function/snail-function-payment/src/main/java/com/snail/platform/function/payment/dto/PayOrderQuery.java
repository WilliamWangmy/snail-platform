package com.snail.platform.function.payment.dto;

import com.snail.platform.framework.core.query.PageQuery;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 职责:管理端订单分页查询契约——筛选字段为空即不限,状态仅接受 PENDING/PAID/CLOSED,
 * 渠道仅接受 ALIPAY/WECHAT,时间区间为闭区间(ISO 局部日期时间)。
 */
public record PayOrderQuery(
        @Min(value = 1, message = "页码从 1 起") Integer pageNum,
        @Min(value = 1, message = "每页至少 1 条")
        @Max(value = 200, message = "每页至多 200 条") Integer pageSize,
        String payNo, // 支付单号模糊匹配,可空
        String bizNo, // 业务单号模糊匹配,可空
        String channelCode, // 渠道精确匹配 ALIPAY/WECHAT,可空
        String status, // 状态精确匹配 PENDING/PAID/CLOSED,可空
        String beginTime, // 创建时间起 ISO 局部时间,可空
        String endTime, // 创建时间止 ISO 局部时间,可空
        String userKeyword) implements PageQuery { // 付款人用户名/昵称/手机号关键字,可空

    public PayOrderQuery {
        pageNum = pageNum == null ? 1 : pageNum;
        pageSize = pageSize == null ? 10 : pageSize;
    }
}
