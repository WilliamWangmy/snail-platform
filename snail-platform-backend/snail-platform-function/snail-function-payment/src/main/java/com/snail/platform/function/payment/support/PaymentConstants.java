package com.snail.platform.function.payment.support;

/**
 * 职责:支付域常量单点——渠道/端/环境/状态/记录类型/权限码/业务标签集中声明,避免魔法字符串散落。
 * 口径:接口字符串状态统一 PENDING/PAID/CLOSED,与数据库 0/1/2 由 {@link PayOrderStatus} 映射;
 * 渠道代码 ALIPAY/WECHAT,端形态 H5/MINIAPP/APP。
 */
public final class PaymentConstants {

    /** 渠道:支付宝 */
    public static final String CHANNEL_ALIPAY = "ALIPAY";

    /** 渠道:微信支付 */
    public static final String CHANNEL_WECHAT = "WECHAT";

    /** 端形态:H5 */
    public static final String TERMINAL_H5 = "H5";

    /** 端形态:微信小程序 */
    public static final String TERMINAL_MINIAPP = "MINIAPP";

    /** 端形态:App */
    public static final String TERMINAL_APP = "APP";

    /** 环境:支付宝沙箱 */
    public static final String ENV_SANDBOX = "SANDBOX";

    /** 环境:支付宝生产 / 微信生产 */
    public static final String ENV_PROD = "PROD";

    /** 环境:微信联调测试(真实接口 + 测试标识) */
    public static final String ENV_TEST = "TEST";

    /** 支付单状态:待支付(DB 0) */
    public static final int ORDER_STATUS_PENDING = 0;

    /** 支付单状态:已支付(DB 1) */
    public static final int ORDER_STATUS_PAID = 1;

    /** 支付单状态:已关闭(DB 2) */
    public static final int ORDER_STATUS_CLOSED = 2;

    /** 渠道尝试状态:进行中/未关闭 */
    public static final int ATTEMPT_STATUS_ACTIVE = 0;

    /** 渠道尝试状态:已确认支付 */
    public static final int ATTEMPT_STATUS_PAID = 1;

    /** 渠道尝试状态:已关闭 */
    public static final int ATTEMPT_STATUS_CLOSED = 2;

    /** 通知状态:无需/未触发 */
    public static final int NOTIFY_STATE_NONE = 0;

    /** 通知状态:待发送 */
    public static final int NOTIFY_STATE_PENDING = 1;

    /** 通知状态:已发送 */
    public static final int NOTIFY_STATE_SENT = 2;

    /** 通知状态:失败待重试 */
    public static final int NOTIFY_STATE_FAILED = 3;

    /**
     * 通知状态:发送中(内部瞬态)。发送前以 CAS 从待发送/失败/超时发送中抢占,
     * 成功后置 2、失败置 3;notify_next_time 同时充当发送中占用超时标记,进程中断后可被补偿任务回收。
     */
    public static final int NOTIFY_STATE_SENDING = 4;

    /** 通知业务标签:支付成功 */
    public static final String BIZ_TYPE_PAYMENT_SUCCESS = "payment_success";

    /** 支付单通知标题 */
    public static final String NOTIFY_TITLE = "支付成功通知";

    /** 支付单币种固定值 */
    public static final String CURRENCY_CNY = "CNY";

    /** 渠道记录类型:异步回调 */
    public static final String RECORD_NOTIFY = "NOTIFY";

    /** 渠道记录类型:查单 */
    public static final String RECORD_QUERY = "QUERY";

    /** 渠道记录类型:关单 */
    public static final String RECORD_CLOSE = "CLOSE";

    /** 渠道记录类型:管理端同步 */
    public static final String RECORD_SYNC = "SYNC";

    /** 渠道记录类型:发起支付下单(渠道调用失败留痕) */
    public static final String RECORD_CREATE = "CREATE";

    /** 处理结果:成功处理 */
    public static final String RESULT_SUCCESS = "SUCCESS";

    /** 处理结果:验签失败 */
    public static final String RESULT_SIGN_FAILED = "SIGN_FAILED";

    /** 处理结果:通知 ID 缺失 */
    public static final String RESULT_NOTIFY_ID_MISSING = "NOTIFY_ID_MISSING";

    /** 处理结果:解析失败 */
    public static final String RESULT_PARSE_FAILED = "PARSE_FAILED";

    /** 处理结果:业务校验失败 */
    public static final String RESULT_BUSINESS_FAILED = "BUSINESS_FAILED";

    /** 处理结果:订单不存在 */
    public static final String RESULT_ORDER_NOT_FOUND = "ORDER_NOT_FOUND";

    /** 处理结果:限流 */
    public static final String RESULT_RATE_LIMITED = "RATE_LIMITED";

    /** 处理结果:处理超时 */
    public static final String RESULT_TIMEOUT = "TIMEOUT";

    /** 处理结果:线程池队列已满 */
    public static final String RESULT_QUEUE_FULL = "QUEUE_FULL";

    /** 处理结果:请求头/体积等入口校验失败 */
    public static final String RESULT_BAD_REQUEST = "BAD_REQUEST";

    /** 处理结果:非成功交易状态已接收忽略 */
    public static final String RESULT_IGNORED = "IGNORED";

    /** 处理结果:渠道调用/处理失败 */
    public static final String RESULT_FAILED = "FAILED";

    /** 权限码:平台渠道配置查看 */
    public static final String PERM_CHANNEL_LIST = "platform:payment:channel:list";

    /** 权限码:平台渠道配置修改 */
    public static final String PERM_CHANNEL_UPDATE = "platform:payment:channel:update";

    /** 权限码:平台订单查看 */
    public static final String PERM_ORDER_LIST = "platform:payment:order:list";

    /** 权限码:平台订单关闭 */
    public static final String PERM_ORDER_CLOSE = "platform:payment:order:close";

    /** 权限码:平台订单同步 */
    public static final String PERM_ORDER_SYNC = "platform:payment:order:sync";

    /** 权限码:通用创建支付单 */
    public static final String PERM_ORDER_CREATE = "platform:payment:order:create";

    /** 权限码:租户订单查看 */
    public static final String PERM_TENANT_ORDER_LIST = "system:payment:order:list";

    /** 移动端最小创建支付单人标识 */
    public static final String CALLER_MOBILE = "mobile";

    /** 常量类禁止实例化 */
    private PaymentConstants() {
    }
}
