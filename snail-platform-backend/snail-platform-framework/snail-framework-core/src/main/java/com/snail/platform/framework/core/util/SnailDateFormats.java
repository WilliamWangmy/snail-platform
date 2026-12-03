package com.snail.platform.framework.core.util;

import java.time.format.DateTimeFormatter;

/**
 * 全平台常用日期时间格式的唯一口径:DateTimeFormatter 线程安全,各模块直接引用常量,不再各自 ofPattern。
 */
public final class SnailDateFormats {

    /** 紧凑日期:yyyyMMdd(统计键日期段等) */
    public static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 紧凑月份:yyyyMM(对象键月份段等) */
    public static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

    /** 文件名时间戳:yyyyMMddHHmmss */
    public static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 展示用日期时间:yyyy-MM-dd HH:mm:ss */
    public static final DateTimeFormatter DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private SnailDateFormats() {
    }
}
