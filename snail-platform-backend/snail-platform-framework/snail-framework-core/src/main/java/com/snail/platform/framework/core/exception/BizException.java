package com.snail.platform.framework.core.exception;

/**
 * 业务异常:携带业务码与可展示文案,由 GlobalExceptionHandler 翻成 R 信封。
 * 系统级故障不用本类,统一按 500 兜底。
 */
public class BizException extends RuntimeException {

    /** 业务错误码,非 0 */
    private final int code;

    /**
     * 构造业务异常
     *
     * @param code    业务错误码
     * @param message 可展示文案
     */
    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    /**
     * 参数或操作被拒绝
     *
     * @param message 可展示文案
     * @return 业务码 400 的异常
     */
    public static BizException badRequest(String message) {
        return new BizException(400, message);
    }

    /**
     * 未认证或凭证失效
     *
     * @param message 可展示文案
     * @return 业务码 401 的异常
     */
    public static BizException unauthorized(String message) {
        return new BizException(401, message);
    }

    /**
     * 已认证但无权限
     *
     * @param message 可展示文案
     * @return 业务码 403 的异常
     */
    public static BizException forbidden(String message) {
        return new BizException(403, message);
    }

    /**
     * @return 业务错误码
     */
    public int getCode() {
        return code;
    }
}
