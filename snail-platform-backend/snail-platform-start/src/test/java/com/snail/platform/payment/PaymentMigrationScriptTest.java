package com.snail.platform.payment;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * 职责:V7 支付迁移脚本静态校验——核对 6 张表、关键唯一键/预置配置/菜单权限种子存在,
 * 不替代真实 MySQL 迁移演练(真实执行作为 06/上线条件跟踪)。
 */
class PaymentMigrationScriptTest {

    @Test
    void v7ScriptShouldContainAllTablesKeysPresetsAndMenus() throws Exception {
        try (InputStream in = getClass().getClassLoader()
                .getResourceAsStream("db/migration/payment/V7__init_payment.sql")) {
            assertNotNull(in, "V7__init_payment.sql 应位于 classpath");
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String table : new String[] {"pay_order", "pay_order_idem", "pay_order_channel",
                    "pay_channel_config", "pay_channel_record", "pay_wechat_miniapp_openid"}) {
                assertTrue(sql.contains("CREATE TABLE " + table), "缺少表: " + table);
            }
            assertTrue(sql.contains("uk_pay_channel_config_code"));
            assertTrue(sql.contains("uk_pay_channel_attempt"));
            assertTrue(sql.contains("uk_pay_record_channel_notify"));
            assertTrue(sql.contains("uk_wx_miniapp_appid_openid"));
            assertTrue(sql.contains("uk_wx_miniapp_appid_user"));
            assertTrue(sql.contains("('ALIPAY', 'SANDBOX', 0, 1)"));
            assertTrue(sql.contains("('WECHAT', 'TEST', 0, 1)"));
            assertTrue(sql.contains("platform:payment:channel:list"));
            assertTrue(sql.contains("platform:payment:order:list"));
            assertTrue(sql.contains("system:payment:order:list"));
            assertTrue(sql.contains("notify_id"));
            assertTrue(sql.contains("external_notify_id"));
        }
    }
}
