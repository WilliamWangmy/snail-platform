package com.snail.platform.framework.core.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 形态保留式脱敏打码:邮箱与手机号按位保留,便于排查时辨认对象又不泄露全量。
 * 按 JSON 键名整体替换的键级脱敏不在这里(那是日志域的口径)。
 */
public final class SnailMaskers {

    /** 邮箱形态:本地部分只留首字符 */
    private static final Pattern EMAIL = Pattern.compile("^(.).*(@.+)$");

    /**
     * 手机号形态:归一化后只认大陆 11 位(前三 + 中间四位 + 后四)。
     * 不用 (\d{3})\d*(\d{4})——那副 \d* 允许空转,7 位短串会切成 "138****0000",中间一位没盖住
     */
    private static final Pattern PHONE = Pattern.compile("(\\d{3})\\d{4}(\\d{4})");

    /** 形态不匹配时的整串替换值:短串、带杂质、非号码文本一律不留可辨识片段 */
    private static final String MASK = "****";

    private SnailMaskers() {
    }

    /**
     * 邮箱打码:a***@domain.com;非邮箱形态原样返回(调用方应先过滤非法地址,这里是兜底)
     *
     * @param address 邮箱地址
     * @return 打码后的地址
     */
    public static String maskEmail(String address) {
        if (address == null || address.isBlank()) {
            return address;
        }
        return EMAIL.matcher(address.trim()).replaceAll("$1***$2");
    }

    /**
     * 手机号打码:138****1111。先剥分隔符与 +86/0086 国家码再判形态;
     * 归一后仍不是号码形态(位数不足、含字母)整串替换,不打未打码的原文
     *
     * @param phone 手机号
     * @return 打码后的号码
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
