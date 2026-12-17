package com.snail.platform.function.payment.controller;

import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.core.response.R;
import com.snail.platform.framework.core.web.ClientIpResolver;
import com.snail.platform.function.payment.dto.MobileOpenidBindRequest;
import com.snail.platform.function.payment.dto.MobileOpenidBindVO;
import com.snail.platform.function.payment.dto.MobileOrderCreateRequest;
import com.snail.platform.function.payment.dto.MobileOrderDetailVO;
import com.snail.platform.function.payment.dto.MobileOrderQuery;
import com.snail.platform.function.payment.dto.MobilePayRequest;
import com.snail.platform.function.payment.dto.PaymentLaunchVO;
import com.snail.platform.function.payment.dto.PayOrderVO;
import com.snail.platform.function.payment.service.PaymentMobileService;
import com.snail.platform.function.payment.service.PaymentOpenidService;
import com.snail.platform.function.payment.service.PaymentOrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职责:移动端支付入口——最小创建、订单/收银台详情、发起支付、我的支付记录、绑定微信小程序 openid;
 * 全部要求登录 + 服务层强制本人数据范围。
 */
@Tag(name = "移动端支付")
@RestController
@RequestMapping("/system/payment/mobile")
public class PaymentMobileController {

    private final PaymentOrderService orderService;
    private final PaymentMobileService mobileService;
    private final PaymentOpenidService openidService;
    private final ClientIpResolver clientIpResolver;

    /** 注入移动端支付、订单、openid 与客户端 IP 解析依赖。 */
    public PaymentMobileController(PaymentOrderService orderService, PaymentMobileService mobileService,
                                   PaymentOpenidService openidService, ClientIpResolver clientIpResolver) {
        this.orderService = orderService;
        this.mobileService = mobileService;
        this.openidService = openidService;
        this.clientIpResolver = clientIpResolver;
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "移动端最小创建支付单")
    @PostMapping("/orders")
    /** 移动端最小创建支付单(标题+金额,付款人/租户取登录上下文)。 */
    public R<PayOrderVO> create(@Valid @RequestBody MobileOrderCreateRequest request) {
        return R.ok(orderService.createMobileOrder(request));
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "移动端我的支付记录(仅本人,创建时间倒序)")
    @GetMapping("/orders")
    /** 分页查询当前登录人全部状态支付记录。 */
    public R<PageResult<PayOrderVO>> page(@Valid MobileOrderQuery query) {
        return R.ok(orderService.pageMobile(query));
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "移动端订单/收银台详情(含可用渠道与 openid 绑定状态)")
    @GetMapping("/orders/{payNo}")
    /** 查询本人订单/收银台详情(可用渠道与 openid 绑定状态)。 */
    public R<MobileOrderDetailVO> detail(@PathVariable String payNo, @RequestParam("terminal") String terminal) {
        return R.ok(mobileService.detail(payNo, terminal));
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "移动端发起支付(返回按端拉起载荷)")
    @PostMapping("/orders/{payNo}/pay")
    /** 发起支付并返回按端拉起载荷。 */
    public R<PaymentLaunchVO> pay(@PathVariable String payNo, @Valid @RequestBody MobilePayRequest request,
                                  HttpServletRequest httpRequest) {
        String clientIp = clientIpResolver.resolve(httpRequest);
        return R.ok(mobileService.initiatePayment(payNo, request, clientIp));
    }

    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "绑定微信小程序 openid")
    @PostMapping("/wx/miniapp/openid")
    /** 绑定微信小程序 openid(仅返回绑定结果与 appId)。 */
    public R<MobileOpenidBindVO> bindOpenid(@Valid @RequestBody MobileOpenidBindRequest request) {
        return R.ok(openidService.bind(request.code()));
    }
}
