package com.snail.platform.framework.job;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 职责:Spring 引擎的装配单点——开启 @Scheduled 并以 snail.job.scheduling 参数自建调度池,
 * Boot 的 TaskSchedulingAutoConfiguration 因 taskScheduler Bean 已存在而整体退避,
 * 池参数从此只有 snail.job.scheduling 一个口径,不再走 spring.task.scheduling 第二来源。
 * 上游:config/job.yml 的 snail.job.scheduling 段;下游:各业务 @Scheduled 方法、JobLockAspect。
 * 口径:enabled=false 时不开 @EnableScheduling、不建池,业务侧 @Scheduled 静默不运行;
 * 优雅关闭默认开启,停机时等在跑的任务收尾,不给重启吞任务留暗坑。
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "snail.job", name = "enabled", havingValue = "true")
public class SnailJobSchedulingConfig {

    /**
     * 平台唯一的 @Scheduled 调度池;生命周期由 ThreadPoolTaskScheduler 自身的 SmartLifecycle
     * 随容器 start/stop,不在此再包一层。
     */
    @Bean
    @ConditionalOnProperty(prefix = "snail.job.scheduling", name = "enabled", havingValue = "true")
    public TaskScheduler snailTaskScheduler(SnailJobProperties properties) {
        SnailJobProperties.Scheduling scheduling = properties.getScheduling();
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(scheduling.getPoolSize());
        scheduler.setThreadNamePrefix(scheduling.getThreadNamePrefix());
        scheduler.setWaitForTasksToCompleteOnShutdown(scheduling.getAwaitTerminationSeconds() > 0);
        if (scheduling.getAwaitTerminationSeconds() > 0) {
            scheduler.setAwaitTerminationSeconds(scheduling.getAwaitTerminationSeconds());
        }
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
