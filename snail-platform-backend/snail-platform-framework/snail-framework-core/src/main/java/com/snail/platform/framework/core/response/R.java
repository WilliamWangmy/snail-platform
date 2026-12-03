package com.snail.platform.framework.core.response;

/**
 * 统一 HTTP 响应信封:code/message/data 三段,成功码恒为 0,失败为非 0 业务码。
 * 所有 Controller 出参与异常翻译结果都由它承载。
 */
public record R<T>(int code, String message, T data) {

    /** 成功码 */
    public static final int SUCCESS = 0;

    /**
     * 成功并携带数据
     *
     * @param data 业务数据
     * @return 成功信封
     */
    public static <T> R<T> ok(T data) {
        return new R<>(SUCCESS, "ok", data);
    }

    /**
     * 成功且无数据(写操作、删除操作的常规返回)
     *
     * @return 成功信封
     */
    public static R<Void> ok() {
        return new R<>(SUCCESS, "ok", null);
    }

    /**
     * 业务失败
     *
     * @param code    业务错误码,非 0
     * @param message 可直接展示给使用者的文案
     * @return 失败信封
     */
    public static R<Void> fail(int code, String message) {
        return new R<>(code, message, null);
    }
}
