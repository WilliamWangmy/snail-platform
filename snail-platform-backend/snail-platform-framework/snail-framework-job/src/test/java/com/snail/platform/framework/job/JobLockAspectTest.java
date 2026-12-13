package com.snail.platform.framework.job;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * JobLockAspect 行为面:抢锁放行、抢锁跳过、异常后仍释放,以及释放失败的吞并口径。
 * Redis 交互全走 mock,不依赖外部中间件。
 */
class JobLockAspectTest {

    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> valueOps = mock(ValueOperations.class);
    private final JobLockAspect aspect = new JobLockAspect(redisTemplate);
    private final JobLock lock = lock("sessionCleanup", "10m");

    private final ProceedingJoinPoint joinPoint = joinPoint();

    private static JobLock lock(String key, String lease) {
        return new JobLock() {
            @Override
            public Class<JobLock> annotationType() {
                return JobLock.class;
            }

            @Override
            public String key() {
                return key;
            }

            @Override
            public String lease() {
                return lease;
            }
        };
    }

    private static ProceedingJoinPoint joinPoint() {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.toShortString()).thenReturn("SnailJobAspectTest.run()");
        when(joinPoint.getSignature()).thenReturn(signature);
        return joinPoint;
    }

    @Test
    void acquiresThenRunsThenReleases() throws Throwable {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(java.time.Duration.class))).thenReturn(Boolean.TRUE);
        Object marker = new Object();
        when(joinPoint.proceed()).thenReturn(marker);

        Object result = aspect.around(joinPoint, lock);

        assertThat(result).isSameAs(marker);
        verify(valueOps).setIfAbsent(eq("snail:job:lock:sessionCleanup"), anyString(), eq(java.time.Duration.ofMinutes(10)));
        verify(redisTemplate).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), anyString());
    }

    @Test
    void skipsWhenLockHeldElsewhere() throws Throwable {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(java.time.Duration.class))).thenReturn(Boolean.FALSE);

        Object result = aspect.around(joinPoint, lock);

        assertThat(result).isNull();
        verify(joinPoint, never()).proceed();
        // 没抢到锁就不存在释放,多余的 DEL 会误伤持锁实例
        verify(redisTemplate, never()).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), anyString());
    }

    @Test
    void releasesEvenWhenBusinessThrows() throws Throwable {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(java.time.Duration.class))).thenReturn(Boolean.TRUE);
        when(joinPoint.proceed()).thenThrow(new IllegalStateException("业务异常"));

        assertThatThrownBy(() -> aspect.around(joinPoint, lock)).isInstanceOf(IllegalStateException.class);
        verify(redisTemplate).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), anyString());
    }

    @Test
    void releaseFailureDoesNotMaskBusinessResult() throws Throwable {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(java.time.Duration.class))).thenReturn(Boolean.TRUE);
        when(joinPoint.proceed()).thenReturn("done");
        Mockito.doThrow(new IllegalStateException("redis down"))
                .when(redisTemplate).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), anyString());

        Object result = aspect.around(joinPoint, lock);

        // 释放失败只留给租期自然过期,不吞业务结果
        assertThat(result).isEqualTo("done");
    }
}
