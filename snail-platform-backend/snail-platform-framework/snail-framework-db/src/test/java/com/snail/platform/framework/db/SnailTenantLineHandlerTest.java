package com.snail.platform.framework.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.snail.platform.framework.core.context.TenantContextHolder;
import java.util.List;
import net.sf.jsqlparser.expression.LongValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 职责:租户过滤处理器的纯单测——多租户 fail-fast、单租户形态固定租户 1、豁免清单与旁路窗口三个口径各自钉桩。
 * 上游:SnailTenantLineHandler;不起 Spring 容器,配置直接 new SnailDbProperties 注入。
 */
class SnailTenantLineHandlerTest {

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    /** 多租户开启:上下文缺失必须炸,放行一条无租户条件的 SQL 等于跨租户越权 */
    @Test
    void enabledModeFailsFastWithoutContext() {
        SnailTenantLineHandler handler = new SnailTenantLineHandler(properties(true));
        assertThrows(IllegalStateException.class, handler::getTenantId);
    }

    /** 多租户开启:上下文在场,注入的值与上下文一致 */
    @Test
    void enabledModeInjectsContextTenant() {
        TenantContextHolder.set(7L);
        SnailTenantLineHandler handler = new SnailTenantLineHandler(properties(true));
        assertEquals(new LongValue(7L), handler.getTenantId());
    }

    /** 单租户形态:无论上下文有无,过滤值恒为租户 1,不再 fail-fast */
    @Test
    void disabledModeFixesTenantToOne() {
        SnailTenantLineHandler handler = new SnailTenantLineHandler(properties(false));
        assertEquals(new LongValue(1L), handler.getTenantId(), "无上下文也应返回租户 1");
        TenantContextHolder.set(42L);
        assertEquals(new LongValue(1L), handler.getTenantId(), "上下文有值也不采纳,恒为租户 1");
    }

    /** 豁免清单:命中(大小写不敏感)放行,未命中仍过滤;旁路窗口优先级最高 */
    @Test
    void ignoreTablesAndBypassWindow() {
        SnailDbProperties properties = properties(true);
        properties.getTenant().setIgnoreTables(List.of("sys_tenant", "sys_oper_log"));
        SnailTenantLineHandler handler = new SnailTenantLineHandler(properties);
        assertTrue(handler.ignoreTable("SYS_TENANT"), "豁免判定大小写不敏感");
        assertFalse(handler.ignoreTable("sys_user"));
        Boolean bypassed = TenantContextHolder.withoutTenant(() -> handler.ignoreTable("sys_user"));
        assertTrue(bypassed, "旁路窗口内一切表豁免");
    }

    /** 构造指定开关状态的配置,豁免清单默认为空 */
    private SnailDbProperties properties(boolean enabled) {
        SnailDbProperties properties = new SnailDbProperties();
        properties.getTenant().setEnabled(enabled);
        return properties;
    }
}
