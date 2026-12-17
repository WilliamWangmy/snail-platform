package com.snail.platform.function.payment.controller;

import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.core.response.R;
import com.snail.platform.framework.log.BusinessType;
import com.snail.platform.framework.log.OperLog;
import com.snail.platform.function.payment.dto.CloseOrderResultVO;
import com.snail.platform.function.payment.dto.PayOrderDetailVO;
import com.snail.platform.function.payment.dto.PayOrderListVO;
import com.snail.platform.function.payment.dto.PayOrderQuery;
import com.snail.platform.function.payment.dto.PayOrderVO;
import com.snail.platform.function.payment.service.PaymentOrderService;
import com.snail.platform.function.payment.support.PaymentConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职责:平台支付订单管理入口——跨租户分页/详情、关闭待支付订单、同步渠道状态;写操作落操作日志。
 */
@Tag(name = "平台支付订单管理")
@RestController
@RequestMapping("/platform/payment/orders")
public class PaymentPlatformOrderController {

    private final PaymentOrderService orderService;

    /** 注入支付单服务。 */
    public PaymentPlatformOrderController(PaymentOrderService orderService) {
        this.orderService = orderService;
    }

    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_ORDER_LIST + "')")
    @Operation(summary = "平台订单分页(跨租户)")
    @GetMapping
    /** 平台跨租户支付订单分页。 */
    public R<PageResult<PayOrderListVO>> page(@Valid PayOrderQuery query) {
        return R.ok(orderService.pagePlatform(query));
    }

    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_ORDER_LIST + "')")
    @Operation(summary = "平台订单详情")
    @GetMapping("/{payNo}")
    /** 平台跨租户支付订单详情。 */
    public R<PayOrderDetailVO> detail(@PathVariable String payNo) {
        return R.ok(orderService.detailPlatform(payNo));
    }

    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_ORDER_CLOSE + "')")
    @OperLog(module = "支付订单管理", businessType = BusinessType.UPDATE)
    @Operation(summary = "关闭待支付订单(先逐渠道查单/关单)")
    @PostMapping("/{payNo}/close")
    /** 平台关闭待支付订单(先逐渠道查单/关单)。 */
    public R<CloseOrderResultVO> close(@PathVariable String payNo) {
        return R.ok(orderService.closeOrder(payNo));
    }

    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_ORDER_SYNC + "')")
    @OperLog(module = "支付订单管理", businessType = BusinessType.UPDATE)
    @Operation(summary = "同步渠道状态")
    @PostMapping("/{payNo}/sync")
    /** 平台同步渠道状态。 */
    public R<PayOrderVO> sync(@PathVariable String payNo) {
        return R.ok(orderService.syncOrder(payNo));
    }
}
