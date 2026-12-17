package com.snail.platform.function.payment.support;

import cn.hutool.core.util.StrUtil;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 职责:支付模块内共享小工具——异常摘要归一、空白转 null、URL 查询参数拼接(兼容 hash 路由),
 * 避免多个服务/控制器/任务各自复制同类实现导致行为漂移。
 */
public final class PaymentSupport {

    /** 工具类禁止实例化。 */
    private PaymentSupport() {
    }

    /**
     * 取异常的可记录摘要:无 message 时回落异常简单类名,不向调用方抛出。
     *
     * @param e 异常,可空
     * @return 非空摘要文本
     */
    public static String safeMessage(Throwable e) {
        if (e == null) {
            return "unknown";
        }
        String message = e.getMessage();
        return message == null ? e.getClass().getSimpleName() : message;
    }

    /**
     * 去空白后空串转 null,便于枚举/字段判空与落库归一。
     *
     * @param value 原始字符串,可空
     * @return 去空白后非空字符串或 null
     */
    public static String trimToNull(String value) {
        return StrUtil.trimToNull(value);
    }

    /**
     * 尽力从 application/x-www-form-urlencoded 原始 body 提取指定字段值(URL 解码一次),
     * 仅用于入口拒绝/超时等失败记录补 external_notify_id 审计,不参与安全判定。
     *
     * @param rawBody 原始表单 body,可空
     * @param name    参数名,非空
     * @return 解码后的参数值,未找到或解码失败返回 null
     */
    public static String bestEffortFormValue(String rawBody, String name) {
        if (rawBody == null || rawBody.isBlank() || name == null) {
            return null;
        }
        for (String pair : rawBody.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq < 0 ? pair : pair.substring(0, eq);
            String rawValue = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                String key = java.net.URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
                if (name.equals(key)) {
                    return trimToNull(java.net.URLDecoder.decode(rawValue, StandardCharsets.UTF_8));
                }
            } catch (IllegalArgumentException ignored) {
                // 非法编码不参与匹配,交给后续验签/校验拒绝
            }
        }
        return null;
    }

    /**
     * 在 URL 上追加查询参数:普通地址拼在 ? 后;含 hash 路由(#/pages/...)时拼在 hash 路由查询串中。
     *
     * @param base  基础地址,非空
     * @param name  参数名,非空
     * @param value 参数值,可空按空串编码
     * @return 追加参数后的地址
     */
    public static String appendQueryParam(String base, String name, String value) {
        String encoded = URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
        int hash = base.indexOf('#');
        if (hash >= 0) {
            String beforeHash = base.substring(0, hash + 1);
            String fragment = base.substring(hash + 1);
            String separator = fragment.contains("?")
                    ? (fragment.endsWith("?") || fragment.endsWith("&") ? "" : "&")
                    : "?";
            return beforeHash + fragment + separator + name + "=" + encoded;
        }
        String separator = base.contains("?")
                ? (base.endsWith("?") || base.endsWith("&") ? "" : "&")
                : "?";
        return base + separator + name + "=" + encoded;
    }
}
