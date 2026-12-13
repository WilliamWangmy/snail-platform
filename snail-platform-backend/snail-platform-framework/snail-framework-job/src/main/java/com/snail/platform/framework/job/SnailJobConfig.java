package com.snail.platform.framework.job;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 职责:定时任务构件的装配单点——配置绑定、总开关一致性校验、Redis 锁面的条件装配。
 * 上游:config/job.yml 的 snail.job 段;下游:SnailJobSchedulingConfig、SnailXxlJobConfig、JobLockAspect。
 * 口径:总开关开着但两个引擎全关,属于"配置说了话又什么都没干"的半配置,启动即失败
 * (对齐 SnailStorageConfig 的校验姿势);引擎各自的完整性校验也在此收敛,不在装配深处散落 if。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SnailJobProperties.class)
@ConditionalOnProperty(prefix = "snail.job", name = "enabled", havingValue = "true")
public class SnailJobConfig {

    public SnailJobConfig(SnailJobProperties properties) {
        if (!properties.isEnabled()) {
            // 总开关关闭即整体不装配,引擎开关遗留不影响启动——完整性只在真的要跑时才校验
            return;
        }
        SnailJobProperties.Scheduling scheduling = properties.getScheduling();
        SnailJobProperties.Xxl xxl = properties.getXxl();
        if (!scheduling.isEnabled() && !xxl.isEnabled()) {
            throw new IllegalStateException(
                    "snail.job.enabled=true 但 scheduling 与 xxl 引擎均未开启,请至少开启一个或直接关总开关,拒绝启动");
        }
        if (scheduling.isEnabled() && scheduling.getPoolSize() < 1) {
            throw new IllegalStateException(
                    "snail.job.scheduling.pool-size 必须 ≥ 1,当前值: " + scheduling.getPoolSize() + ",拒绝启动");
        }
        if (xxl.isEnabled()) {
            if (isBlank(xxl.getAdminAddresses()) || isBlank(xxl.getAppName()) || isBlank(xxl.getAccessToken())) {
                throw new IllegalStateException(
                        "snail.job.xxl.enabled=true 时 admin-addresses/app-name/access-token 全部必填"
                                + "(access-token 一律环境变量注入,共享配置不留真实默认值),拒绝启动");
            }
            if (xxl.getLogRetentionDays() < 1) {
                throw new IllegalStateException(
                        "snail.job.xxl.log-retention-days 必须 ≥ 1,当前值: " + xxl.getLogRetentionDays() + ",拒绝启动");
            }
        }
    }

    /**
     * Redis 分布式锁面:framework-redis 在类路径且 StringRedisTemplate 可注入才装配;
     * 业务侧 @JobLock 注解即用,无 Redis 环境注解静默透传(任务照样执行,靠调度中心路由兜底)。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    static class JobLockAspectConfiguration {

        @Bean
        public JobLockAspect jobLockAspect(StringRedisTemplate redisTemplate) {
            return new JobLockAspect(redisTemplate);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
