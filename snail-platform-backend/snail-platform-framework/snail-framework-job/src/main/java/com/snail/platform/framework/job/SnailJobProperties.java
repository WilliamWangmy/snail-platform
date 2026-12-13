package com.snail.platform.framework.job;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 职责:定时任务构件的配置单点——总开关、Spring 引擎与 xxl-job 引擎各自的连接参数。
 * 上游:config/job.yml 的 snail.job 段;下游:SnailJobConfig、SnailJobSchedulingConfig、SnailXxlJobConfig。
 * 口径:enabled=false 时整体不装配,两个引擎全关也算关闭;引擎各自 enabled 时其配置完整性
 * 在 SnailJobConfig 装配时校验,缺失即拒绝启动,不给静默降级(对齐 storage/JWT 校验姿势)。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "snail.job")
public class SnailJobProperties {

    /** 总开关:false = 双引擎都不装配,业务侧 @Scheduled/@XxlJob 静默不运行 */
    private boolean enabled = false;

    /** Spring 引擎配置 */
    private final Scheduling scheduling = new Scheduling();

    /** xxl-job 引擎配置 */
    private final Xxl xxl = new Xxl();

    /** Spring @Scheduled 引擎;多实例防重复执行靠 @JobLock,不在此层面解决 */
    @Getter
    @Setter
    public static class Scheduling {

        /** 引擎开关:false = 不开 @EnableScheduling,业务侧 @Scheduled 静默不运行 */
        private boolean enabled = false;

        /** 调度线程池大小:池太小会排队互吞,监控采样与清理类任务至少给 4(对齐原 B8-01 口径) */
        private int poolSize = 4;

        /** 调度线程名前缀,线程 dump 与日志定位用 */
        private String threadNamePrefix = "snail-job-";

        /**
         * 优雅关闭等待秒数:停机时等在跑的任务收尾,超时强杀;
         * 0 = 不等待,直接关闭池(长任务会被中断)
         */
        private int awaitTerminationSeconds = 30;
    }

    /** xxl-job 执行器参数;enabled=true 时除 port 外全部必填,与调度中心 admin 侧必须配套同版本 */
    @Getter
    @Setter
    public static class Xxl {

        /** 引擎开关:false = 不装配执行器,不向 admin 注册 */
        private boolean enabled = false;

        /** 调度中心地址,集群逗号分隔;必填 */
        private String adminAddresses;

        /** 执行器名称,调度中心按它分组路由;必填且全局唯一 */
        private String appName;

        /** 通讯令牌,必须与调度中心一致;必填,凭据一律环境变量注入 */
        private String accessToken;

        /** 执行器内嵌服务端口,admin 回调与注册走它 */
        private int port = 9999;

        /** 任务执行日志目录;空 = 用 xxl-job 默认路径 */
        private String logPath;

        /** 任务执行日志保留天数 */
        private int logRetentionDays = 30;
    }
}
