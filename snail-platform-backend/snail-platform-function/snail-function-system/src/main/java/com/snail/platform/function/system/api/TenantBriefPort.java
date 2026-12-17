package com.snail.platform.function.system.api;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * 职责:租户简要信息与有效性查询端口——跨模块展示 tenantName 与校验目标租户有效性的唯一合法出口。
 * 口径:sys_tenant 为平台级 ignore 表,本端口只暴露最小字段快照,不把 Tenant 内部实体泄露给调用方。
 * 上游:支付等业务模块(平台订单列表 tenantName、通用创建目标租户校验);下游:tenant 子域实现。
 */
public interface TenantBriefPort {

    /**
     * 按租户 ID 集批量取简要信息,不存在的 ID 静默缺席。
     *
     * @param tenantIds 租户 ID 集,可为 null/空
     * @return 租户简要信息列表
     */
    List<TenantBrief> briefs(Collection<Long> tenantIds);

    /**
     * 目标租户是否可用:租户存在、状态正常(0)且未到期(expireTime 为空视为不限)。
     *
     * @param tenantId 租户 ID,可为 null(返回 false)
     * @return 可用即 true
     */
    boolean isAvailable(Long tenantId);

    /**
     * 租户简要快照(用于订单展示与归属校验,不含联系人等敏感字段)。
     *
     * @param tenantId   租户 ID
     * @param tenantCode 租户标识
     * @param name       租户名称
     * @param status     状态:0 正常 1 停用
     * @param expireTime 到期时间,null 为不限
     */
    record TenantBrief(
            Long tenantId,
            String tenantCode,
            String name,
            Integer status,
            LocalDateTime expireTime) {
    }
}
