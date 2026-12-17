package com.snail.platform.function.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.snail.platform.function.payment.entity.PayOrder;

/**
 * 职责:pay_order 表数据访问;条件更新与分页由服务层通过 LambdaUpdateWrapper/LambdaQueryWrapper 表达。
 */
public interface PayOrderMapper extends BaseMapper<PayOrder> {
}
