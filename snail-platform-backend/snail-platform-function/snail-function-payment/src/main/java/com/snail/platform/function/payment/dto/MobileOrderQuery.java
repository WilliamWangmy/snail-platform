package com.snail.platform.function.payment.dto;

import com.snail.platform.framework.core.query.PageQuery;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 职责:移动端我的支付记录分页查询契约(仅页码与条数,数据范围强制本人)。
 */
public record MobileOrderQuery(
        @Min(value = 1, message = "页码从 1 起") Integer pageNum, // 页码,从 1 起,空默认 1
        @Min(value = 1, message = "每页至少 1 条")
        @Max(value = 200, message = "每页至多 200 条") Integer pageSize) implements PageQuery { // 每页条数,1~200,空默认 10

    /** 紧凑构造器:空页码/页大小归一为默认值 */
    public MobileOrderQuery {
        pageNum = pageNum == null ? 1 : pageNum;
        pageSize = pageSize == null ? 10 : pageSize;
    }
}
