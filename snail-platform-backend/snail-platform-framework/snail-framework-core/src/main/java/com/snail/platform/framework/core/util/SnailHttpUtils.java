package com.snail.platform.framework.core.util;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * HTTP/URL 通用小工具:Basic 认证头拼装与 URL 尾斜杠规整,纯 JDK 实现,不含任何业务语义。
 */
public final class SnailHttpUtils {

    private SnailHttpUtils() {
    }

    /**
     * 拼装 HTTP Basic 认证头值:Base64(user:pass)
     *
     * @param username 用户名
     * @param password 口令
     * @return 形如 "Basic xxxxx" 的 Authorization 头值(是否携带由调用方判空决定)
     */
    public static String basicAuth(String username, String password) {
        String auth = Base64.getEncoder().encodeToString(
                (username + ":" + password).getBytes(StandardCharsets.UTF_8));
        return "Basic " + auth;
    }

    /**
     * 去掉 URL 末尾的斜杠,便于与路径段拼接
     *
     * @param url 原始 URL
     * @return 去尾斜杠后的 URL
     */
    public static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
