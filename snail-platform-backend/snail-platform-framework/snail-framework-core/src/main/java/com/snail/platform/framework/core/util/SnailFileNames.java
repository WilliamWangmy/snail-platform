package com.snail.platform.framework.core.util;

import java.util.regex.Pattern;

/**
 * 文件名与字节换算的通用规则:清洗文件名(去路径段、替换非法字符、保扩展名截断),不含任何业务校验文案。
 */
public final class SnailFileNames {

    /** 字节换算 MB 的基数 */
    public static final long BYTES_PER_MB = 1024L * 1024L;

    /** 清洗后文件名的最大长度(通用文件系统上限) */
    public static final int MAX_LENGTH = 255;

    /** 文件名非法字符:路径分隔符与控制字符,清洗时统一替换 */
    private static final Pattern ILLEGAL_CHARS = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");

    private SnailFileNames() {
    }

    /**
     * 清洗文件名:去路径段(浏览器可能原样传全路径)→ 替换非法字符 → 修剪空白 → 超长时从尾段截断(保住扩展名)。
     * 结果可能为空串,是否拒绝由调用方决定
     *
     * @param original 原始文件名
     * @return 清洗后的文件名,可能为空串
     */
    public static String sanitizeFileName(String original) {
        String name = original;
        int lastSlash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (lastSlash >= 0) {
            name = name.substring(lastSlash + 1);
        }
        name = ILLEGAL_CHARS.matcher(name).replaceAll("_").trim();
        return name.length() > MAX_LENGTH
                ? name.substring(name.length() - MAX_LENGTH)
                : name;
    }
}
