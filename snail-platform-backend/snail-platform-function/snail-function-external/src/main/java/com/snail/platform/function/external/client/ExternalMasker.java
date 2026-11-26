package com.snail.platform.function.external.client;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 职责:第三方流水落库前的地址脱敏单点——邮箱与手机号按位打码,密钥类字段根本不进快照。
 * 与 SensitiveDataMasker 的分工:那个按 JSON 键名整体替换值,本类按地址形态部分保留(排查要看得出是哪个人/哪个号),
 * 两者叠加使用:客户端先用本类打码地址,再经 SensitiveDataMasker 兜底键级脱敏。
 * 上游:SmtpMailClient 及将来的短信/IP 客户端;下游:调用流水 request/response 列。
 */
public final class ExternalMasker {

    /** 邮箱形态:本地部分只留首字符 */
    private static final Pattern EMAIL = Pattern.compile("^(.).*(@.+)$");

    /**
     * 手机号形态:归一化后只认大陆 11 位(前三 + 中间四位 + 后四)。
     * 不用 `(\d{3})\d*(\d{4})`——那副 \d* 允许空转,7 位短串会切成 "138****0000",中间一位没盖住。
     */
    private static final Pattern PHONE = Pattern.compile("(\\d{3})\\d{4}(\\d{4})");

    /** 形态不匹配时的整串替换值:短串、带杂质、非号码文本一律不留可辨识片段 */
    private static final String MASK = "****";

    private ExternalMasker() {
    }

    /** 邮箱打码:a***@domain.com;非邮箱形态原样返回(调用方应先过滤非法地址,这里是兜底) */
    public static String maskEmail(String address) {
        if (address == null || address.isBlank()) {
            return address;
        }
        return EMAIL.matcher(address.trim()).replaceAll("$1***$2");
    }

    /**
     * 手机号打码:138****1111。
     * 先归一再判形态:剥分隔符与 +86/0086 国家码,否则 "+86 138-0000-1111" 落到不匹配分支、
     * 或带着前缀错切前三位。归一后仍不是号码形态(位数不足、含字母、空号段)整串替换,
     * 旧写法在这里 return 入参原文,等于把未打码的手机号写进流水(见 B7-01)。
     */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return phone;
        }
        String digits = phone.trim().replaceAll("[\\s()\\-.]", "");
        if (digits.startsWith("0086")) {
            digits = digits.substring(4);
        } else if (digits.startsWith("+86")) {
            digits = digits.substring(3);
        }
        Matcher matcher = PHONE.matcher(digits);
        return matcher.matches() ? matcher.replaceFirst("$1****$2") : MASK;
    }
}
