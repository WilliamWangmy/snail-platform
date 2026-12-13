package com.snail.platform.framework.job;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 职责:xxl-job 引擎的装配单点——按 snail.job.xxl 参数组装 XxlJobSpringExecutor 并随容器起停。
 * 上游:config/job.yml 的 snail.job.xxl 段;下游:业务侧 @XxlJob handler 的注册与调度回调。
 * 口径:参数完整性已在 SnailJobConfig 装配期校验,这里只做平移不二次判断;
 * admin 侧版本必须与本模块 xxl-job-core 配套(3.4.x),错版本注册/回调协议不保证兼容。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "snail.job", name = "enabled", havingValue = "true")
public class SnailXxlJobConfig {

    /**
     * 执行器:initMethod=start 向 admin 注册并开启内嵌回调端口,destroyMethod=destroy 反注册;
     * 调度中心路由策略(第一个/轮询/分片)控制多实例不重复执行,本模块不再叠本地锁。
     */
    @Bean(initMethod = "start", destroyMethod = "destroy")
    @ConditionalOnProperty(prefix = "snail.job.xxl", name = "enabled", havingValue = "true")
    public XxlJobSpringExecutor xxlJobSpringExecutor(SnailJobProperties properties) {
        SnailJobProperties.Xxl xxl = properties.getXxl();
        XxlJobSpringExecutor executor = new XxlJobSpringExecutor();
        executor.setAdminAddresses(xxl.getAdminAddresses());
        executor.setAppname(xxl.getAppName());
        executor.setAccessToken(xxl.getAccessToken());
        executor.setPort(xxl.getPort());
        if (xxl.getLogPath() != null && !xxl.getLogPath().isBlank()) {
            executor.setLogPath(xxl.getLogPath());
        }
        executor.setLogRetentionDays(xxl.getLogRetentionDays());
        return executor;
    }
}
