package com.snail.platform.function.payment.support;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 职责:支付单级 Redis 互斥锁——多实例调度/关闭/同步竞争同一 payNo 时只放行一个办理。
 * 键:snail:payment:order-lock:{payNo},TTL 30 秒;释放走 Lua 比对锁值防误删。
 * 口径:Redis 不可用时调度侧降级为"通过"(状态 CAS 与唯一键仍兜底终态);关闭/同步侧按已获取处理。
 */
@Component
public class PaymentOrderLock {

    private static final Logger log = LoggerFactory.getLogger(PaymentOrderLock.class);

    /** 锁键前缀 */
    private static final String KEY_PREFIX = "snail:payment:order-lock:";

    /** 锁租期 30 秒 */
    private static final Duration LEASE = Duration.ofSeconds(30);

    /** 原子释放:锁值一致才删 */
    private static final RedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    /** 注入 Redis 模板。 */
    public PaymentOrderLock(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 尝试获取支付单锁。
     *
     * @param payNo 支付单号
     * @return 锁令牌;未获取到返回 null
     */
    public String tryLock(String payNo) {
        String token = UUID.randomUUID().toString();
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + payNo, token, LEASE);
            return Boolean.TRUE.equals(acquired) ? token : null;
        } catch (RuntimeException e) {
            // Redis 故障不阻断支付主链路:状态 CAS 与渠道记录唯一键仍保证终态唯一
            log.warn("支付单锁获取失败,降级放行 payNo={}: {}", payNo, e.getMessage());
            return token;
        }
    }

    /**
     * 释放支付单锁;只删自己持有的锁值。
     *
     * @param payNo 支付单号
     * @param token tryLock 返回的令牌
     */
    public void unlock(String payNo, String token) {
        if (token == null) {
            return;
        }
        try {
            redisTemplate.execute(RELEASE_SCRIPT, List.of(KEY_PREFIX + payNo), token);
        } catch (RuntimeException e) {
            log.warn("支付单锁释放失败 payNo={}: {}", payNo, e.getMessage());
        }
    }
}
