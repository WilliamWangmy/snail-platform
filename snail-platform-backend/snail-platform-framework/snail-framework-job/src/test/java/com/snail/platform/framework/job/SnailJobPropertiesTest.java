package com.snail.platform.framework.job;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SnailJobProperties 绑定与默认值:配置面是公共代码的契约,默认值漂移会让
 * job.yml 只写开关不写参数的部署悄悄换行为,在这里钉死。
 */
class SnailJobPropertiesTest {

    private SnailJobProperties bind(Map<String, String> source) {
        return new Binder(new MapConfigurationPropertySource(source))
                .bind("snail.job", Bindable.of(SnailJobProperties.class)).get();
    }

    @Test
    void defaultsAreConservative() {
        SnailJobProperties properties = bind(Map.of("snail.job.enabled", "true"));
        assertThat(properties.isEnabled()).isTrue();
        // 双引擎默认全关,总开关开了不等于引擎开了,一致性校验会拦
        assertThat(properties.getScheduling().isEnabled()).isFalse();
        assertThat(properties.getXxl().isEnabled()).isFalse();
        // 池参数默认值对齐 B8-01 口径
        assertThat(properties.getScheduling().getPoolSize()).isEqualTo(4);
        assertThat(properties.getScheduling().getThreadNamePrefix()).isEqualTo("snail-job-");
        assertThat(properties.getScheduling().getAwaitTerminationSeconds()).isEqualTo(30);
        // xxl 执行器端口与日志保留默认值
        assertThat(properties.getXxl().getPort()).isEqualTo(9999);
        assertThat(properties.getXxl().getLogRetentionDays()).isEqualTo(30);
    }

    @Test
    void bindsNestedEngineConfig() {
        SnailJobProperties properties = bind(Map.ofEntries(
                Map.entry("snail.job.enabled", "true"),
                Map.entry("snail.job.scheduling.enabled", "true"),
                Map.entry("snail.job.scheduling.pool-size", "8"),
                Map.entry("snail.job.scheduling.thread-name-prefix", "biz-job-"),
                Map.entry("snail.job.scheduling.await-termination-seconds", "0"),
                Map.entry("snail.job.xxl.enabled", "true"),
                Map.entry("snail.job.xxl.admin-addresses", "http://a/xxl-job-admin,http://b/xxl-job-admin"),
                Map.entry("snail.job.xxl.app-name", "snail-platform"),
                Map.entry("snail.job.xxl.access-token", "secret"),
                Map.entry("snail.job.xxl.port", "19999"),
                Map.entry("snail.job.xxl.log-path", "/data/applogs/xxl-job"),
                Map.entry("snail.job.xxl.log-retention-days", "7")));
        assertThat(properties.getScheduling().getPoolSize()).isEqualTo(8);
        assertThat(properties.getScheduling().getThreadNamePrefix()).isEqualTo("biz-job-");
        assertThat(properties.getScheduling().getAwaitTerminationSeconds()).isZero();
        assertThat(properties.getXxl().getAdminAddresses()).contains(",");
        assertThat(properties.getXxl().getAppName()).isEqualTo("snail-platform");
        assertThat(properties.getXxl().getPort()).isEqualTo(19999);
        assertThat(properties.getXxl().getLogPath()).isEqualTo("/data/applogs/xxl-job");
        assertThat(properties.getXxl().getLogRetentionDays()).isEqualTo(7);
    }

    @Test
    void leaseParsingAcceptsDurationStyleAndRejectsJunk() {
        assertThat(SnailJobKeys.lease("10m")).isEqualTo(Duration.ofMinutes(10));
        assertThat(SnailJobKeys.lease("30s")).isEqualTo(Duration.ofSeconds(30));
        assertThat(SnailJobKeys.lease("1h")).isEqualTo(Duration.ofHours(1));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> SnailJobKeys.lease("ten minutes"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duration 风格");
    }

    @Test
    void lockKeyFormatIsPinned() {
        assertThat(SnailJobKeys.JOB_LOCK).isEqualTo("snail:job:lock:");
        assertThat(SnailJobKeys.lock("sessionCleanup")).isEqualTo("snail:job:lock:sessionCleanup");
    }
}
