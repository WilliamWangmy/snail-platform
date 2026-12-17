package com.snail.platform.function.system.tenant.service;

import com.snail.platform.function.system.api.TenantBriefPort;
import com.snail.platform.function.system.tenant.entity.SysTenant;
import com.snail.platform.function.system.tenant.mapper.SysTenantMapper;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * 职责:TenantBriefPort 的唯一实现——按租户 ID 批量取名称/状态/到期时间,并判定租户当前是否可用。
 * 上游:支付模块经 system.api 包调用;下游:sys_tenantMapper(平台级 ignore 表)。
 * 口径:状态 0 正常,到期时间 null 为不限;到期时间等于当前时刻视为不可用。
 */
@Service
public class TenantBriefServiceImpl implements TenantBriefPort {

    /** 租户状态:0 正常 */
    private static final int STATUS_ACTIVE = 0;

    /** 租户表读 */
    private final SysTenantMapper tenantMapper;

    /** 注入租户表读 */
    public TenantBriefServiceImpl(SysTenantMapper tenantMapper) {
        this.tenantMapper = tenantMapper;
    }

    /** 按租户 ID 集批量读取简要信息,空集直接返回空列表 */
    @Override
    public List<TenantBrief> briefs(Collection<Long> tenantIds) {
        if (tenantIds == null || tenantIds.isEmpty()) {
            return List.of();
        }
        List<Long> distinct = tenantIds.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return List.of();
        }
        return tenantMapper.selectBatchIds(distinct).stream()
                .map(tenant -> new TenantBrief(tenant.getTenantId(), tenant.getTenantCode(),
                        tenant.getName(), tenant.getStatus(), tenant.getExpireTime()))
                .toList();
    }

    /** 判定租户存在、状态正常且未到期 */
    @Override
    public boolean isAvailable(Long tenantId) {
        if (tenantId == null) {
            return false;
        }
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || !Objects.equals(tenant.getStatus(), STATUS_ACTIVE)) {
            return false;
        }
        LocalDateTime expireTime = tenant.getExpireTime();
        return expireTime == null || expireTime.isAfter(LocalDateTime.now());
    }
}
