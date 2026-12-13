package com.snail.platform.framework.job;

import org.springframework.boot.convert.DurationStyle;

/**
 * 职责:job 域 Redis 键名的收口处——分布式锁键全平台单点,业务侧不手拼裸键。
 * 口径:对齐 SnailRedisKeys,全部键以 snail: 开头,job 域为 snail:job:lock:{key}。
 * 上游:JobLockAspect;下游:Valkey。
 */
public final class SnailJobKeys {

    /** 任务锁键前缀:snail:job:lock: */
    public static final String JOB_LOCK = "snail:job:lock:";

    private SnailJobKeys() {
    }

    /** 任务锁键:snail:job:lock:{key},key 取 @JobLock.key(),业务侧保证全平台唯一 */
    public static String lock(String key) {
        return JOB_LOCK + key;
    }

    /** @JobLock.lease 的 Duration 风格解析收口:非法值在此抛出,不在切面里散落 try */
    public static java.time.Duration lease(String lease) {
        try {
            return DurationStyle.detectAndParse(lease);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("@JobLock.lease 必须是 Duration 风格字符串(如 10m/30s/1h),当前值: " + lease, e);
        }
    }
}
