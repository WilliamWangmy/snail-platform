package com.snail.platform.function.payment.controller;

import com.snail.platform.framework.core.response.R;
import com.snail.platform.framework.log.BusinessType;
import com.snail.platform.framework.log.OperLog;
import com.snail.platform.function.payment.dto.PayOrderCreateRequest;
import com.snail.platform.function.payment.dto.PayOrderVO;
import com.snail.platform.function.payment.service.PaymentOrderService;
import com.snail.platform.function.payment.support.PaymentConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职责:平台受控 HTTP 通用创建支付单入口(权限码 platform:payment:order:create);
 * 校验目标租户/付款人归属并以目标租户上下文执行幂等创建。
 */
@Tag(name = "支付单通用创建")
@RestController
@RequestMapping("/system/payment/order")
public class PaymentOrderController {

    private final PaymentOrderService orderService;

    /** 注入支付单服务。 */
    public PaymentOrderController(PaymentOrderService orderService) {
        this.orderService = orderService;
    }

    /** 通用创建支付单:按业务单号幂等返回原单或新单。 */
    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_ORDER_CREATE + "')")
    @OperLog(module = "支付单管理", businessType = BusinessType.INSERT)
    @Operation(summary = "通用创建支付单(业务单号幂等)")
    @PostMapping("/create")
    public R<PayOrderVO> create(@Valid @RequestBody PayOrderCreateRequest request) {
        return R.ok(orderService.createFromHttp(request));
    }
}
