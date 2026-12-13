package com.snail.platform.framework.job;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 职责:Spring 引擎任务的防重复执行标记——多实例部署时同一 @Scheduled 方法各实例都会触发,
 * 标上本注解后由 JobLockAspect 用 Redis SETNX 保证同一时刻全集群只有一个实例在跑。
 * 上游:业务侧 @Scheduled 方法;下游:JobLockAspect。
 * 口径:抢不到锁 = 直接跳过本次触发并记日志,不排队不等待——任务语义是周期性,
 * 下个周期自然会补;xxl-job 场景不使用本注解,防重复由调度中心路由策略负责。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface JobLock {

    /** 锁标识,全平台唯一;实际 Redis 键为 snail:job:lock:{key}(见 SnailJobKeys) */
    String key();

    /**
     * 锁租期,Duration 风格字符串(如 10m、30s、1h)。
     * 必须大于任务最长执行时间:持锁实例崩溃时,其他实例最迟在租期到期后接管。
     */
    String lease() default "10m";
}
