package com.snail.platform.framework.core.context;

import java.util.List;

/**
 * 当前登录人快照:认证过滤器一次装配,业务侧直接取人员/组织/角色信息,不必回查数据库。
 * 快照不参与判权,判权由权限码每请求解析。
 */
public record LoginUser(
        /* 用户 ID */
        Long userId,
        /* 租户 ID */
        Long tenantId,
        /* 租户名称 */
        String tenantName,
        /* 登录名 */
        String username,
        /* 显示名 */
        String nickname,
        /* 所属组织 ID */
        Long orgId,
        /* 所属组织名称 */
        String orgName,
        /* 令牌版本:改密/重置/停用/强制下线时自增;与令牌 ver 声明不一致视同已吊销,最小快照为 null */
        Long tokenVersion,
        /* 生效角色,恒非 null */
        List<RoleInfo> roles,
        /* 是否待强制改密 */
        boolean passwordChangeRequired) {

    /** 角色摘要 */
    public record RoleInfo(
            /* 角色 ID */
            Long roleId,
            /* 角色标识,如 admin */
            String roleCode,
            /* 角色名称 */
            String roleName) {
    }

    /** 归一化角色列表:null 落空集,其余转不可变副本 */
    public LoginUser {
        roles = roles == null ? List.of() : List.copyOf(roles);
    }

    /**
     * 最小快照:用户已不存在或解析端口缺省时的兜底,只带令牌身份
     *
     * @param userId   用户 ID
     * @param tenantId 租户 ID
     * @param username 登录名
     * @param orgId    所属组织 ID
     * @return 最小快照
     */
    public static LoginUser minimal(Long userId, Long tenantId, String username, Long orgId) {
        return new LoginUser(userId, tenantId, null, username, null, orgId, null, null, List.of(), false);
    }
}
