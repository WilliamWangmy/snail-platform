package com.snail.platform.function.system.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.system.api.UserBriefPort;
import com.snail.platform.function.system.role.entity.SysUserRole;
import com.snail.platform.function.system.role.mapper.SysUserRoleMapper;
import com.snail.platform.function.system.tenant.entity.SysTenant;
import com.snail.platform.function.system.tenant.mapper.SysTenantMapper;
import com.snail.platform.function.system.user.entity.SysUser;
import com.snail.platform.function.system.user.mapper.SysUserMapper;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 职责:UserBriefPort 的唯一实现——收件人快照与扇出取人的用户面数据源。
 * briefs 走当前租户口径;enabledUsersOfTenant 自行切到目标租户窗口,调用方无需关心上下文。
 * 上游:notify 与 workflow 模块经 api 包调用;下游:sys_user/sys_user_role/sys_tenant 读
 * (既有白名单边 user->tenant、user->role,不新增跨子域边)。
 */
@Service
public class UserBriefService implements UserBriefPort {

    /** 用户启用状态:0 正常 */
    private static final int STATUS_ACTIVE = 0;

    /** 关键字检索返回上限:超过即提示缩小关键字,防一次拉全量 */
    private static final int KEYWORD_SEARCH_LIMIT = 500;

    /** 用户表读,简要信息事实源 */
    private final SysUserMapper userMapper;

    /** 授权行读,按角色取成员用(关联表不带租户列,租户边界由 sys_user 的过滤现出) */
    private final SysUserRoleMapper userRoleMapper;

    /** 租户表读,ignore 表,扇出前的存在性/状态校验 */
    private final SysTenantMapper tenantMapper;

    public UserBriefService(SysUserMapper userMapper, SysUserRoleMapper userRoleMapper,
                            SysTenantMapper tenantMapper) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.tenantMapper = tenantMapper;
    }

    @Override
    public List<UserBrief> briefs(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        List<Long> distinct = userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return List.of();
        }
        return userMapper.selectBatchIds(distinct).stream().map(UserBriefService::toBrief).toList();
    }

    @Override
    public List<UserBrief> enabledUsersOfTenant(Long tenantId) {
        SysTenant tenant = tenantMapper.selectById(tenantId);
        if (tenant == null) {
            throw BizException.badRequest("租户不存在");
        }
        if (Objects.equals(tenant.getStatus(), 1)) {
            throw BizException.badRequest("租户已停用");
        }
        return TenantContextHolder.asTenant(tenantId, () -> userMapper.selectList(
                        Wrappers.<SysUser>lambdaQuery().eq(SysUser::getStatus, STATUS_ACTIVE)))
                .stream().map(UserBriefService::toBrief).toList();
    }

    /** 目标租户内按用户 ID 取启用用户,不存在/停用/跨租户返回 empty */
    @Override
    public Optional<UserBrief> briefInTenant(Long tenantId, Long userId) {
        if (tenantId == null || userId == null) {
            return Optional.empty();
        }
        SysUser user = TenantContextHolder.asTenant(tenantId, () -> userMapper.selectById(userId));
        if (user == null || !Objects.equals(user.getStatus(), STATUS_ACTIVE)
                || !Objects.equals(user.getTenantId(), tenantId)) {
            return Optional.empty();
        }
        return Optional.of(toBrief(user));
    }

    /** 按用户名/昵称/手机号模糊匹配用户 ID,单租户或跨租户窗口执行,超过上限拒绝 */
    @Override
    public List<Long> searchUserIdsByKeyword(String keyword, Long tenantId) {
        if (keyword == null || keyword.isBlank()) {
            return List.of();
        }
        String trimmed = keyword.trim();
        java.util.function.Supplier<List<Long>> query = () -> userMapper.selectList(
                        Wrappers.<SysUser>lambdaQuery()
                                .select(SysUser::getUserId)
                                .and(w -> w.like(SysUser::getUsername, trimmed)
                                        .or().like(SysUser::getNickname, trimmed)
                                        .or().like(SysUser::getPhone, trimmed))
                                .last("LIMIT " + (KEYWORD_SEARCH_LIMIT + 1)))
                .stream().map(SysUser::getUserId).toList();
        List<Long> result = tenantId != null
                ? TenantContextHolder.asTenant(tenantId, query)
                : TenantContextHolder.withoutTenant(query);
        if (result.size() > KEYWORD_SEARCH_LIMIT) {
            throw BizException.badRequest("匹配用户过多，请缩小关键字范围");
        }
        return result;
    }

    @Override
    public List<Long> enabledUserIdsOfRole(Long roleId) {
        if (roleId == null) {
            return List.of();
        }
        List<Long> memberIds = userRoleMapper.selectList(
                        Wrappers.<SysUserRole>lambdaQuery().eq(SysUserRole::getRoleId, roleId))
                .stream().map(SysUserRole::getUserId).toList();
        return briefs(memberIds).stream()
                .filter(brief -> Objects.equals(brief.status(), STATUS_ACTIVE))
                .map(UserBrief::userId)
                .toList();
    }

    private static UserBrief toBrief(SysUser user) {
        return new UserBrief(user.getUserId(), user.getUsername(), user.getNickname(),
                user.getEmail(), user.getPhone(), user.getStatus());
    }
}
