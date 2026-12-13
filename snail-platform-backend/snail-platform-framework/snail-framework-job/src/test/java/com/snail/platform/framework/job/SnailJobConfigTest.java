package com.snail.platform.framework.job;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SnailJobConfig 装配期校验:半配置/矛盾配置启动即失败的口径在这里钉死,
 * 不给"跑到第一次触发才发现没配对"留暗坑(对齐 SnailStorageConfig 测试姿势)。
 */
class SnailJobConfigTest {

    private static SnailJobProperties enabledProps() {
        SnailJobProperties properties = new SnailJobProperties();
        properties.setEnabled(true);
        return properties;
    }

    @Test
    void masterOnWithBothEnginesOffIsRejected() {
        SnailJobProperties properties = enabledProps();
        assertThatThrownBy(() -> new SnailJobConfig(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("均未开启");
    }

    @Test
    void masterOffPassesThrough() {
        // 总开关关闭即整体不装配,一致性不再校验——引擎开关留着不影响启动
        SnailJobProperties properties = new SnailJobProperties();
        properties.setEnabled(false);
        properties.getXxl().setEnabled(true);
        assertThatCode(() -> new SnailJobConfig(properties)).doesNotThrowAnyException();
    }

    @Test
    void schedulingEnabledWithTinyPoolIsRejected() {
        SnailJobProperties properties = enabledProps();
        properties.getScheduling().setEnabled(true);
        properties.getScheduling().setPoolSize(0);
        assertThatThrownBy(() -> new SnailJobConfig(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pool-size");
    }

    @Test
    void xxlEnabledWithMissingRequiredFieldsIsRejected() {
        SnailJobProperties properties = enabledProps();
        properties.getXxl().setEnabled(true);
        assertThatThrownBy(() -> new SnailJobConfig(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("admin-addresses/app-name/access-token");
    }

    @Test
    void xxlEnabledWithShortRetentionIsRejected() {
        SnailJobProperties properties = enabledProps();
        SnailJobProperties.Xxl xxl = properties.getXxl();
        xxl.setEnabled(true);
        xxl.setAdminAddresses("http://admin/xxl-job-admin");
        xxl.setAppName("snail-platform");
        xxl.setAccessToken("secret");
        xxl.setLogRetentionDays(0);
        assertThatThrownBy(() -> new SnailJobConfig(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("log-retention-days");
    }

    @Test
    void fullyConfiguredPasses() {
        SnailJobProperties properties = enabledProps();
        properties.getScheduling().setEnabled(true);
        SnailJobProperties.Xxl xxl = properties.getXxl();
        xxl.setEnabled(true);
        xxl.setAdminAddresses("http://admin/xxl-job-admin");
        xxl.setAppName("snail-platform");
        xxl.setAccessToken("secret");
        assertThatCode(() -> new SnailJobConfig(properties)).doesNotThrowAnyException();
    }
}
