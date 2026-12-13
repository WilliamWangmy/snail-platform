package com.snail.platform.framework.job;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 职责:@JobLock 的执行面——Redis SETNX 抢锁,抢到才放行目标方法,执行完原子释放。
 * 上游:业务侧 @JobLock 方法;下游:SnailJobKeys(键名与租期解析)、Valkey。
 * 口径:抢不到锁 = 本次触发直接跳过(记 warn,不排队不等待);持锁实例崩溃时锁随租期过期,
 * 其他实例最迟一个租期后接管。释放走 Lua 比对锁值,只删自己抢到的锁——任务执行超过租期、
 * 锁已被他人持有的场景下,误删会把并发口子撕开。
 */
@Slf4j
@Aspect
public class JobLockAspect {

    /** 原子释放:锁值一致才 DEL,避免超时场景误删他人的锁 */
    private static final RedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    public JobLockAspect(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Around("@annotation(jobLock)")
    public Object around(ProceedingJoinPoint joinPoint, JobLock jobLock) throws Throwable {
        String lockKey = SnailJobKeys.lock(jobLock.key());
        Duration lease = SnailJobKeys.lease(jobLock.lease());
        String lockValue = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, lockValue, lease);
        if (!Boolean.TRUE.equals(acquired)) {
            log.warn("job lock {} 持有中(租期 {}),本次触发跳过,方法: {}", lockKey, lease,
                    joinPoint.getSignature().toShortString());
            return null;
        }
        try {
            return joinPoint.proceed();
        } finally {
            release(lockKey, lockValue);
        }
    }

    private void release(String lockKey, String lockValue) {
        try {
            redisTemplate.execute(RELEASE_SCRIPT, List.of(lockKey), lockValue);
        } catch (RuntimeException e) {
            // 释放失败只影响锁提前过期的等待窗口,任务本身已跑完,不向上抛吞掉业务结果
            log.warn("job lock {} 释放失败,等待租期自然过期: {}", lockKey, e.getMessage());
        }
    }
}
