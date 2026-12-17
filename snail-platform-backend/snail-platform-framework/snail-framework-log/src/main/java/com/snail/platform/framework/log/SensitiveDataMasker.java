package com.snail.platform.framework.log;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 职责:param/result JSON 落库前的脱敏单点——名单内字段的字符串值一律替换为 ******。
 * 上游:OperLogAspect;下游:sys_oper_log.param / result 列。
 * 口径:名单是约定而非穷举(password、手机号、证件号、验证码类),新增敏感字段只改 SENSITIVE_KEYS 一处;
 * 只处理字符串值——这些字段在 DTO 里本就是 String,数值型不存在"泄露原文"的形态。
 */
public final class SensitiveDataMasker {

    /** 脱敏替换值 */
    public static final String MASK = "******";

    /** 敏感字段名单:整键精确匹配、不区分大小写,不做子串(防把 passwordPolicy 这类配置键误伤) */
    private static final List<String> SENSITIVE_KEYS = List.of(
            "password", "newPassword", "oldPassword", "rawPassword", "adminPassword",
            "phone", "mobile", "contactPhone", "idCard", "idNumber", "bankCard",
            "captchaCode",
            // 支付渠道凭据与密文列:渠道配置保存/日志/流水任何入参出参都不得出现明文
            "merchantPrivateKey", "alipayPublicKey", "wechatPublicKey", "platformPublicKey",
            "apiV3Key", "miniappAppSecret", "appSecret",
            "merchantPrivateKeyCiphertext", "platformPublicKeyCiphertext",
            "apiV3KeyCiphertext", "miniappAppSecretCiphertext");

    /**
     * 键名是否命中敏感名单:供 OperLogAspect 判裸形参(方法参数名叫 password 的 String 实参)。
     * 裸值不在 JSON 里,SENSITIVE_PAIR 的键值形态吃不到它,只能按名字判(见 B2-05)。
     */
    public static boolean isSensitiveKey(String name) {
        return name != null && SENSITIVE_KEYS.stream().anyMatch(key -> key.equalsIgnoreCase(name));
    }

    /**
     * 由名单一次性拼出的替换正则:捕获 "键" 与冒号,吃掉紧随其后的字符串值。
     * 值部分用转义感知形态 (?:[^"\\]|\\.)*——先吃普通字符与转义对,遇到真正的收尾引号才停,
     * 保证 "password":"ab\"cd" 这类含转义引号的值被整体替换,不残留后半段明文。
     */
    private static final Pattern SENSITIVE_PAIR = Pattern.compile(
            "(\"(?:" + String.join("|", SENSITIVE_KEYS) + ")\"\\s*:\\s*)\"(?:[^\"\\\\]|\\\\.)*\"",
            Pattern.CASE_INSENSITIVE);

    private SensitiveDataMasker() {
    }

    /**
     * 对 JSON 文本做键级脱敏:`"key":"value"` 且 key 命中名单时值替换为 ******。
     * 直接扫原文而非反解析对象——切面拿到的已是序列化字符串,为脱敏再建对象树不值当;
     * 值按转义感知形态整体吞掉,含转义引号、反斜杠等异常形态都不会产生半脱敏残留。
     */
    public static String mask(String json) {
        if (json == null || json.isEmpty()) {
            return json;
        }
        return SENSITIVE_PAIR.matcher(json).replaceAll("$1\"" + MASK + "\"");
    }
}
