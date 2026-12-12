package com.snail.platform.function.system.role.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.db.SnailDbProperties;
import com.snail.platform.framework.security.authority.AuthorityChecker;
import com.snail.platform.function.system.menu.entity.SysMenu;
import com.snail.platform.function.system.menu.entity.SysRoleMenu;
import com.snail.platform.function.system.menu.mapper.SysMenuMapper;
import com.snail.platform.function.system.menu.mapper.SysRoleMenuMapper;
import com.snail.platform.function.system.role.dto.MenuRouteVO;
import com.snail.platform.function.system.role.dto.RoleMenuNodeVO;
import com.snail.platform.function.system.role.entity.SysRole;
import com.snail.platform.function.system.role.entity.SysUserRole;
import com.snail.platform.function.system.role.mapper.SysRoleMapper;
import com.snail.platform.function.system.role.mapper.SysUserRoleMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import com.snail.platform.function.system.support.CacheEvictor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:角色与菜单的授权面——角色授权树、整包授权(平台面二次判权+分面合并)、当前用户菜单树。
 * 当前用户菜单树住在 role 子域:它以"用户被授了哪些菜单"为事实源,菜单子域不得反向依赖角色。
 * 授权口径:持有 platform:role:assign-menu 才可提交 platform 面菜单;否则只替换租户面授权,
 * 平台面既有授权原样保留,租户管理员无法顺手抹掉平台授权。
 * 无论有无平台码,提交的菜单带出的权限码必须 ⊆ 操作者自身码集(UserPermissionService 展开),
 * 否则 assign-menu 一枚码就能把整棵树铺进自己的角色。
 * 缓存:授权变更清空 userPerms;菜单树本身不缓存,授权立即反映到导航。
 * 上游:RoleMenuController、MenuRouteController;下游:sys_role/sys_user_role/sys_menu/sys_role_menu 读,授权写。
 */
@Service
public class RoleMenuService {

    /** 平台面菜单的授予码;无此码只能授租户面 */
    private static final String PLATFORM_ASSIGN = "platform:role:assign-menu";

    /** 角色启用状态:0 正常 */
    private static final int STATUS_ACTIVE = 0;

    /** 类型:目录 */
    private static final int TYPE_DIR = 1;

    /** 类型:按钮 */
    private static final int TYPE_BUTTON = 3;

    /** 展示端:管理端 */
    private static final int TARGET_ADMIN = 1;

    /** 展示端:数据大屏 */
    private static final int TARGET_DASHBOARD = 2;

    /** 展示端:外链 */
    private static final int TARGET_EXTERNAL = 3;

    /** 展示端:流程端 */
    private static final int TARGET_WORKFLOW = 4;

    /** 展示端:移动端(app/小程序) */
    private static final int TARGET_MOBILE = 5;

    /** 归属面:平台 */
    private static final int SCOPE_PLATFORM = 1;

    /** 归属面:租户 */
    private static final int SCOPE_TENANT = 2;

    /** 租户管理菜单的权限码前缀:多租户关闭时整枝隐藏(全库口径:仅租户管理枝挂此码) */
    private static final String TENANT_PERM_PREFIX = "platform:tenant:";

    /** 角色表读,授权前确认角色存在 */
    private final SysRoleMapper roleMapper;

    /** 用户-角色读,解析当前用户 */
    private final SysUserRoleMapper userRoleMapper;

    /** 角色-菜单授权读写 */
    private final SysRoleMenuMapper roleMenuMapper;

    /** 菜单目录读 */
    private final SysMenuMapper menuMapper;

    /** 缓存失效出口:授权变更走编程式提交后失效,与全平台其余写路径同一口径 */
    private final CacheEvictor cacheEvictor;

    /** 授权链的码集尺子:提交的菜单带出哪些权限码、操作者自己有哪些码,都由它算 */
    private final UserPermissionService userPermissionService;

    /** db 配置:多租户开关在此读,单租户形态下租户管理菜单整枝不下发 */
    private final SnailDbProperties dbProperties;

    public RoleMenuService(SysRoleMapper roleMapper, SysUserRoleMapper userRoleMapper,
                           SysRoleMenuMapper roleMenuMapper, SysMenuMapper menuMapper,
                           CacheEvictor cacheEvictor, UserPermissionService userPermissionService,
                           SnailDbProperties dbProperties) {
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.roleMenuMapper = roleMenuMapper;
        this.menuMapper = menuMapper;
        this.cacheEvictor = cacheEvictor;
        this.userPermissionService = userPermissionService;
        this.dbProperties = dbProperties;
    }

    /**
     * 当前用户菜单树:target=1 管理端(含外链),2 数据大屏,4 流程端,5 移动端,各端各取各树。
     * 口径:内置 admin 隐式持有租户面全部菜单,其余人只看显式授权;按钮不入口径;
     * 父目录未授权但子菜单已授权时,目录作为容器补入;空目录与停用链整枝剪掉。
     */
    public List<MenuRouteVO> currentRoutes(Long userId, int target) {
        List<Long> roleIds = userRoleMapper.selectList(Wrappers.<SysUserRole>lambdaQuery()
                        .eq(SysUserRole::getUserId, userId))
                .stream().map(SysUserRole::getRoleId).distinct().toList();
        if (roleIds.isEmpty()) {
            return List.of();
        }
        List<SysRole> activeRoles = roleMapper.selectBatchIds(roleIds).stream()
                .filter(role -> Integer.valueOf(STATUS_ACTIVE).equals(role.getStatus()))
                .toList();
        if (activeRoles.isEmpty()) {
            return List.of();
        }

        List<SysMenu> all = menuMapper.selectList(Wrappers.<SysMenu>lambdaQuery()
                .orderByAsc(SysMenu::getSort).orderByAsc(SysMenu::getMenuId));
        Map<Long, SysMenu> menuById = new LinkedHashMap<>();
        for (SysMenu menu : all) {
            menuById.put(menu.getMenuId(), menu);
        }
        Set<Long> activeIds = new HashSet<>();
        for (SysMenu menu : all) {
            if (MenuChains.active(menu, menuById)) {
                activeIds.add(menu.getMenuId());
            }
        }
        Set<Long> granted = new HashSet<>();
        for (SysRoleMenu grant : roleMenuMapper.selectList(Wrappers.<SysRoleMenu>lambdaQuery()
                .in(SysRoleMenu::getRoleId, activeRoles.stream().map(SysRole::getRoleId).toList()))) {
            granted.add(grant.getMenuId());
        }

        boolean superAdmin = activeRoles.stream().anyMatch(UserPermissionService::isSuperAdmin);
        Set<Long> selected = new LinkedHashSet<>();
        for (SysMenu menu : all) {
            if (!activeIds.contains(menu.getMenuId())) {
                continue;
            }
            // 多租户关闭时租户管理整枝不进 selected:导航不显示,父链补入也无从把它带回来
            if (tenantManagementMenu(menu)) {
                continue;
            }
            // 语义 A 的导航侧落点:超管吞掉租户面全部菜单,平台面仍只认下面的显式授权行
            boolean eligible = superAdmin && Integer.valueOf(SCOPE_TENANT).equals(menu.getScope());
            if (eligible || granted.contains(menu.getMenuId())) {
                selected.add(menu.getMenuId());
            }
        }

        Set<Long> kept = new LinkedHashSet<>();
        for (Long menuId : selected) {
            SysMenu menu = menuById.get(menuId);
            if (menu == null || !planeMatches(menu.getTarget(), target)
                    || Objects.equals(menu.getMenuType(), TYPE_BUTTON)) {
                continue;
            }
            kept.add(menuId);
            // 逐层补父:授权的叶子必须有目录当容器才算"可见",父本身没授权也要补进来
            Long parentId = menu.getParentId();
            while (parentId != null && parentId != 0L) {
                SysMenu parent = menuById.get(parentId);
                // 父链断在停用链或另一个展示端上:就地收口,剩下的半截父级不如不要
                if (parent == null || !activeIds.contains(parentId)
                        || !planeMatches(parent.getTarget(), target)) {
                    break;
                }
                if (Objects.equals(parent.getMenuType(), TYPE_DIR)) {
                    kept.add(parentId);
                }
                parentId = parent.getParentId();
            }
        }

        // 两遍走:先按 kept 摊平成 ID->节点,再挂 children,顺序直接继承查询的 sort 升序
        Map<Long, MenuRouteVO> nodes = new LinkedHashMap<>();
        for (SysMenu menu : all) {
            if (kept.contains(menu.getMenuId())) {
                nodes.put(menu.getMenuId(), MenuRouteVO.of(menu));
            }
        }
        List<MenuRouteVO> roots = new ArrayList<>();
        for (MenuRouteVO node : nodes.values()) {
            MenuRouteVO parent = node.parentId() == null ? null : nodes.get(node.parentId());
            // 找不到父的三种情形(本就无父 / 父未入 kept / parentId 自指的脏数据)同按根层收口
            if (parent != null && !Objects.equals(parent.menuId(), node.menuId())) {
                parent.children().add(node);
            } else {
                roots.add(node);
            }
        }
        // prune 边剪边答:返回 false 的枝连同其整棵子树在下钻时被摘掉
        roots.removeIf(node -> !prune(node));
        return roots;
    }

    /**
     * 多租户关闭(snail.db.tenant.enabled=false)时需要整枝隐藏的菜单:
     * 平台面(scope=1)挂 platform:tenant:* 权限码的租户管理枝(目录 200 及其按钮 2001/2002)。
     * 全库口径核实:仅租户管理枝挂此码,平台文件等复用 platform:tenant:list 的接口不受菜单剪枝影响;
     * 多租户开启时本判定恒为 false,零影响。
     */
    private boolean tenantManagementMenu(SysMenu menu) {
        return !dbProperties.getTenant().isEnabled()
                && Integer.valueOf(SCOPE_PLATFORM).equals(menu.getScope())
                && menu.getPermCode() != null
                && menu.getPermCode().startsWith(TENANT_PERM_PREFIX);
    }

    /** 角色授权树:平台面仅对持 platform:role:assign-menu 者可见;checked 反映当前授权行 */
    public List<RoleMenuNodeVO> roleMenuTree(Long roleId) {
        requireRole(roleId);
        boolean platformVisible = AuthorityChecker.has(PLATFORM_ASSIGN);
        Set<Long> granted = new HashSet<>();
        for (SysRoleMenu grant : roleMenuMapper.selectList(Wrappers.<SysRoleMenu>lambdaQuery()
                .eq(SysRoleMenu::getRoleId, roleId))) {
            granted.add(grant.getMenuId());
        }
        List<SysMenu> all = menuMapper.selectList(Wrappers.<SysMenu>lambdaQuery()
                .orderByAsc(SysMenu::getSort).orderByAsc(SysMenu::getMenuId));
        Map<Long, RoleMenuNodeVO> nodes = new LinkedHashMap<>();
        for (SysMenu menu : all) {
            // 无平台码时平台面菜单连节点都不建:授权树不显示,也就无从勾选
            if (!platformVisible && Integer.valueOf(SCOPE_PLATFORM).equals(menu.getScope())) {
                continue;
            }
            // 多租户关闭时租户管理枝同样不建节点:勾选一个不可用的页面没有意义
            if (tenantManagementMenu(menu)) {
                continue;
            }
            nodes.put(menu.getMenuId(), RoleMenuNodeVO.of(menu, granted.contains(menu.getMenuId())));
        }
        List<RoleMenuNodeVO> roots = new ArrayList<>();
        for (SysMenu menu : all) {
            RoleMenuNodeVO node = nodes.get(menu.getMenuId());
            if (node == null) {
                continue;
            }
            RoleMenuNodeVO parent = menu.getParentId() == null ? null : nodes.get(menu.getParentId());
            // 父级被上面筛掉时子菜单升为根层:树少一层目录,但租户面菜单仍授得出去
            if (parent != null && !Objects.equals(parent.menuId(), node.menuId())) {
                parent.children().add(node);
            } else {
                roots.add(node);
            }
        }
        return roots;
    }

    /**
     * 整包授权:持平台码者全量替换;否则只替换租户面,平台面既有行保留。
     * 提交平台面菜单但无平台码 → 403,不静默丢弃。
     * 三道闸从外到内:①角色存在性(租户窗口)②平台面资格 ③码集包含——历史缺口是③,
     * 持 assign-menu 但业务码极窄的操作者可以把整棵树铺进自己角色,下一请求即生效(见 B2-02)。
     * 内置角色(is_system=1)在此之上再加一道:持平台码者整包替换时不得让平台面授权净减少
     * (见 B2-04,是 requireBuiltinReadOnly 写禁之外对授权口单独设计的内置角色保护);无平台码者走的删除口本就排除平台行。
     */
    @Transactional
    public void assign(Long roleId, List<Long> menuIds) {
        SysRole role = requireRole(roleId);
        Set<Long> distinct = new LinkedHashSet<>(menuIds);
        List<SysMenu> menus = distinct.isEmpty() ? List.of() : menuMapper.selectBatchIds(distinct);
        // 数量对不上说明提交的 ID 里有已删或不存在的菜单:整包拒,不悄悄丢掉那几个
        if (menus.size() != distinct.size()) {
            throw BizException.badRequest("菜单不存在");
        }
        boolean canAssignPlatform = AuthorityChecker.has(PLATFORM_ASSIGN);
        boolean touchesPlatform = menus.stream()
                .anyMatch(menu -> Integer.valueOf(SCOPE_PLATFORM).equals(menu.getScope()));
        if (touchesPlatform && !canAssignPlatform) {
            throw new AccessDeniedException("无权限授予平台菜单");
        }
        requireCodesCoveredByOperator(menus);
        // 平台面菜单 id 集:既要给"只清租户面"的删除做排除,也要给下面的内置角色净减少校验当对照
        Set<Long> platformMenuIds = new LinkedHashSet<>(menuMapper.selectList(Wrappers.<SysMenu>lambdaQuery()
                        .eq(SysMenu::getScope, SCOPE_PLATFORM))
                .stream().map(SysMenu::getMenuId).toList());
        // 只有"无平台码"那条删除口(notIn 平台面)会把平台行留下;持码者的整包删除是先删后插,
        // 漏提交任一平台节点就等于把它永久删掉。所以净减少只在 canAssignPlatform 分支判,否则会把没删的东西判成事故。
        if (Integer.valueOf(1).equals(role.getIsSystem()) && canAssignPlatform) {
            Set<Long> grantedPlatform = roleMenuMapper.selectList(Wrappers.<SysRoleMenu>lambdaQuery()
                            .eq(SysRoleMenu::getRoleId, roleId))
                    .stream().map(SysRoleMenu::getMenuId)
                    .filter(platformMenuIds::contains)
                    .collect(Collectors.toSet());
            List<Long> dropped = grantedPlatform.stream().filter(menuId -> !distinct.contains(menuId))
                    .sorted().toList();
            if (!dropped.isEmpty()) {
                throw BizException.badRequest("内置角色的平台面授权不得减少,本次缺少菜单: " + dropped);
            }
        }

        if (canAssignPlatform) {
            roleMenuMapper.delete(Wrappers.<SysRoleMenu>lambdaQuery()
                    .eq(SysRoleMenu::getRoleId, roleId));
        } else {
            if (platformMenuIds.isEmpty()) {
                roleMenuMapper.delete(Wrappers.<SysRoleMenu>lambdaQuery()
                        .eq(SysRoleMenu::getRoleId, roleId));
            } else {
                // notIn 平台面 = 只清租户面既有授权,让别的入口授出去的平台行原样留着
                roleMenuMapper.delete(Wrappers.<SysRoleMenu>lambdaQuery()
                        .eq(SysRoleMenu::getRoleId, roleId)
                        .notIn(SysRoleMenu::getMenuId, platformMenuIds));
            }
        }
        // 逐行插:sys_role_menu 是纯关系表,BaseMapper 没有批量口;提交集最多就是整棵菜单树,量级不用优化
        for (Long menuId : distinct) {
            SysRoleMenu grant = new SysRoleMenu();
            grant.setRoleId(roleId);
            grant.setMenuId(menuId);
            roleMenuMapper.insert(grant);
        }
        cacheEvictor.evictAll("userPerms");
    }

    /** 存在性闸:经租户窗口查不到即拒(他租户角色与不存在的 ID 同形,不额外区分) */
    private SysRole requireRole(Long roleId) {
        SysRole role = roleMapper.selectById(roleId);
        if (role == null) {
            throw BizException.badRequest("角色不存在");
        }
        return role;
    }

    /**
     * 码集闸:提交菜单带出的权限码,必须全部落在操作者自己持有的码集内。
     * 目录/外链无码,不参与比对——父目录跟着有码的子节点走,本身不构成扩权。
     * 与 UserService.requireCodesCoveredByOperator 同一把尺(UserPermissionService 展开),
     * 但文案各留一份:这里点名的是菜单权限码,那里点名的是被授出的角色。
     */
    private void requireCodesCoveredByOperator(List<SysMenu> menus) {
        Set<String> operatorCodes = userPermissionService.authoritiesOf(LoginUserContextHolder.userId());
        List<String> missing = menus.stream()
                .map(SysMenu::getPermCode)
                .filter(code -> code != null && !code.isBlank())
                .filter(code -> !operatorCodes.contains(code))
                .distinct().sorted().toList();
        if (missing.isEmpty()) {
            return;
        }
        String preview = String.join(", ", missing.subList(0, Math.min(5, missing.size())));
        throw BizException.forbidden("不能授予自身没有的权限: " + preview
                + (missing.size() > 5 ? " 等 " + missing.size() + " 项" : ""));
    }

    /** 展示端路由口径:管理端(1)含外链(3),数据大屏(2)/流程端(4)/移动端(5)各自独占一棵树 */
    private static boolean planeMatches(int menuTarget, int requestedTarget) {
        return switch (requestedTarget) {
            case TARGET_ADMIN -> menuTarget == TARGET_ADMIN || menuTarget == TARGET_EXTERNAL;
            case TARGET_DASHBOARD, TARGET_WORKFLOW, TARGET_MOBILE -> menuTarget == requestedTarget;
            default -> false;
        };
    }

    /** 自底向上剪枝:空目录不成导航;页面与外链即使无子也保留 */
    private static boolean prune(MenuRouteVO node) {
        node.children().removeIf(child -> !prune(child));
        return !Objects.equals(node.menuType(), TYPE_DIR) || !node.children().isEmpty();
    }
}
