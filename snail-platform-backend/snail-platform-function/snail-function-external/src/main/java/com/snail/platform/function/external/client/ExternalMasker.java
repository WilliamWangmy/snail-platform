package com.snail.platform.function.external.client;

import com.snail.platform.framework.core.util.SnailMaskers;

/**
 * 职责:第三方流水落库前的地址脱敏单点(打码实现在 core 的 SnailMaskers,本类保留模块内的编排口径)。
 * 与 SensitiveDataMasker 的分工:那个按 JSON 键名整体替换值,本类按地址形态部分保留(排查要看得出是哪个人/哪个号),
 * 两者叠加使用:客户端先用本类打码地址,再经 SensitiveDataMasker 兜底键级脱敏。
 * 上游:SmtpMailClient 及将来的短信/IP 客户端;下游:调用流水 request/response 列。
 */
public final class ExternalMasker {

    private ExternalMasker() {
    }

    /** 邮箱打码:a***@domain.com;非邮箱形态原样返回 */
    public static String maskEmail(String address) {
        return SnailMaskers.maskEmail(address);
    }

    /** 手机号打码:138****1111;非号码形态整串替换 */
    public static String maskPhone(String phone) {
        return SnailMaskers.maskPhone(phone);
    }
}
