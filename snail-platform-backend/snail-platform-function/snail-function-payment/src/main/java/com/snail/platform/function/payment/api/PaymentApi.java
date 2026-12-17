package com.snail.platform.function.payment.api;

/**
 * 职责:支付模块跨模块进程内端口——平台内部业务模块经 api 包创建支付单,不走 HTTP/鉴权链。
 * 口径:按 (tenantId, caller, bizNo) 幂等;服务在目标租户上下文校验与落库;
 * 当前线程租户上下文与 command.tenantId 不一致且无平台创建权限时抛 403。
 */
public interface PaymentApi {

    /**
     * 创建支付单(幂等):同租户 + 调用方 + 业务单号存在待支付/已支付返回原单;
     * 原单均已关闭时 CAS 重建新支付单。
     *
     * @param command 创建命令(caller/bizNo/title/amountFen/payerUserId/tenantId 必填)
     * @return 支付单简要信息
     */
    PaymentOrderBrief createOrder(PaymentCreateCommand command);
}
