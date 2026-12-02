package com.snail.platform.framework.db;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.snail.platform.framework.core.context.TenantContextHolder;
import java.util.Locale;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;

/**
 * 职责:决定租户拦截器给哪些语句注入 tenant_id、注入谁的值、哪些表豁免。
 * 多租户开启(snail.db.tenant.enabled=true,默认)时值只认 TenantContextHolder,
 * 上下文缺失视为编程错误直接抛出,宁可崩也不放行一条无租户条件的 SQL。
 * 单租户形态(enabled=false)时过滤值恒为租户 1(平台自身):insert 仍由拦截器自动填充,
 * 查询附加 tenant_id=1 对单租户数据是无害 no-op;租户管理接口与菜单由功能模块按开关自行收口。
 * 上游:MybatisPlusConfig 装配进拦截器链;下游:JSqlParser 改写 SQL。
 */
public class SnailTenantLineHandler implements TenantLineHandler {

    /** 租户判别列名,全库口径统一 */
    private static final String TENANT_COLUMN = "tenant_id";

    /** 单租户形态下的固定租户:平台自身,种子数据与 DB 列默认值同口径 */
    private static final long DEFAULT_TENANT_ID = 1L;

    /** 豁免清单配置 */
    private final SnailDbProperties properties;

    public SnailTenantLineHandler(SnailDbProperties properties) {
        this.properties = properties;
    }

    /**
     * 注入的租户值。多租户开启时无上下文即抛错——放行一条无租户条件的 SQL 等于跨租户越权;
     * 单租户形态下恒为租户 1,匿名 permitAll 端点也不必再炸认证链。
     */
    @Override
    public Expression getTenantId() {
        if (!properties.getTenant().isEnabled()) {
            return new LongValue(DEFAULT_TENANT_ID);
        }
        Long tenantId = TenantContextHolder.get();
        if (tenantId == null) {
            throw new IllegalStateException("租户上下文未注入:租户托管表的查询必须在认证后的线程上执行");
        }
        return new LongValue(tenantId);
    }

    /** 租户判别列名,全库统一 tenant_id */
    @Override
    public String getTenantIdColumn() {
        return TENANT_COLUMN;
    }

    /** 豁免判定:旁路窗口内全表放行,其余只认配置清单(大小写不敏感比较) */
    @Override
    public boolean ignoreTable(String tableName) {
        // 旁路窗口(登录窄路径)内一切表豁免;窗口由 TenantContextHolder.withoutTenant 成对管理
        if (TenantContextHolder.isBypassed()) {
            return true;
        }
        String normalized = tableName.toLowerCase(Locale.ROOT);
        return properties.getTenant().getIgnoreTables().stream()
                .anyMatch(t -> t.toLowerCase(Locale.ROOT).equals(normalized));
    }
}
