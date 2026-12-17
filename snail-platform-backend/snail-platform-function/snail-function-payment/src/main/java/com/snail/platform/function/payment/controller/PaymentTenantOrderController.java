package com.snail.platform.function.payment.controller;

import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.core.response.R;
import com.snail.platform.function.payment.dto.PayOrderDetailVO;
import com.snail.platform.function.payment.dto.PayOrderListVO;
import com.snail.platform.function.payment.dto.PayOrderQuery;
import com.snail.platform.function.payment.service.PaymentOrderService;
import com.snail.platform.function.payment.support.PaymentConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职责:租户支付订单只读入口——仅本租户分页/详情,不接受 tenantId 参数,无关闭/同步操作。
 */
@Tag(name = "租户支付订单")
@RestController
@RequestMapping("/system/payment/orders")
public class PaymentTenantOrderController {

    private final PaymentOrderService orderService;

    /** 注入支付单服务。 */
    public PaymentTenantOrderController(PaymentOrderService orderService) {
        this.orderService = orderService;
    }

    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_TENANT_ORDER_LIST + "')")
    @Operation(summary = "本租户订单分页")
    @GetMapping
    /** 本租户支付订单分页(租户拦截器过滤)。 */
    public R<PageResult<PayOrderListVO>> page(@Valid PayOrderQuery query) {
        return R.ok(orderService.pageTenant(query));
    }

    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_TENANT_ORDER_LIST + "')")
    @Operation(summary = "本租户订单详情")
    @GetMapping("/{payNo}")
    /** 本租户支付订单详情(跨租户按不存在拒绝)。 */
    public R<PayOrderDetailVO> detail(@PathVariable String payNo) {
        return R.ok(orderService.detailTenant(payNo));
    }
}
