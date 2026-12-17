package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.payment.dto.PayOrderVO;
import com.snail.platform.function.payment.support.PayOrderStatus;
import org.junit.jupiter.api.Test;

/**
 * 职责:支付金额换算与状态映射纯逻辑单测,不依赖数据库。
 */
class PaymentOrderServiceTest {

    @Test
    void parseAmountFenShouldConvertExactYuanString() {
        assertEquals(1L, PaymentOrderService.parseAmountFen("0.01"));
        assertEquals(1234L, PaymentOrderService.parseAmountFen("12.34"));
        assertEquals(10000L, PaymentOrderService.parseAmountFen("100"));
        assertThrows(BizException.class, () -> PaymentOrderService.parseAmountFen("0"));
        assertThrows(BizException.class, () -> PaymentOrderService.parseAmountFen("-1"));
        assertThrows(BizException.class, () -> PaymentOrderService.parseAmountFen("12.345"));
        assertThrows(BizException.class, () -> PaymentOrderService.parseAmountFen("abc"));
    }

    @Test
    void yuanAndStatusMapping() {
        assertEquals("12.34", PayOrderVO.yuanOf(1234));
        assertEquals(PayOrderStatus.PENDING, PayOrderStatus.fromCode(0));
        assertEquals(PayOrderStatus.PAID, PayOrderStatus.fromCode(1));
        assertEquals(PayOrderStatus.CLOSED, PayOrderStatus.fromCode(2));
        assertThrows(IllegalStateException.class, () -> PayOrderStatus.fromCode(9));
        assertEquals(PayOrderStatus.PAID, PayOrderStatus.parseQueryValue("PAID"));
        assertEquals(null, PayOrderStatus.parseQueryValue(""));
        assertThrows(BizException.class, () -> PayOrderStatus.parseQueryValue("paid"));
    }
}
