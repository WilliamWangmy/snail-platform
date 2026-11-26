package com.snail.platform.function.system.user.service;

import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.db.PageAssembler;
import com.snail.platform.framework.db.datascope.DataScopeContextHolder;
import com.snail.platform.framework.db.datascope.DataScopeFilter;
import com.snail.platform.framework.excel.ExcelExporter;
import com.snail.platform.framework.excel.ExcelImporter;
import com.snail.platform.function.system.org.entity.SysOrg;
import com.snail.platform.function.system.org.mapper.SysOrgMapper;
import com.snail.platform.function.system.role.entity.SysRole;
import com.snail.platform.function.system.role.entity.SysUserRole;
import com.snail.platform.function.system.role.mapper.SysRoleMapper;
import com.snail.platform.function.system.role.mapper.SysUserRoleMapper;
import com.snail.platform.function.system.role.service.DataScopeService;
import com.snail.platform.function.system.role.service.UserPermissionService;
import com.snail.platform.function.system.support.CacheEvictor;
import com.snail.platform.function.system.tenant.entity.SysTenant;
import com.snail.platform.function.system.tenant.mapper.SysTenantMapper;
import com.snail.platform.function.system.user.dto.UserCreateRequest;
import com.snail.platform.function.system.user.dto.UserCreatedVO;
import com.snail.platform.function.system.user.dto.UserImportRow;
import com.snail.platform.function.system.user.dto.UserImportVO;
import com.snail.platform.function.system.user.dto.UserQuery;
import com.snail.platform.function.system.user.dto.UserUpdateRequest;
import com.snail.platform.function.system.user.dto.UserIdentityVO;
import com.snail.platform.function.system.user.dto.UserVO;
import com.snail.platform.function.system.user.entity.SysUser;
import com.snail.platform.function.system.user.entity.SysUserIdentity;
import com.snail.platform.function.system.user.mapper.SysUserMapper;
import com.snail.platform.function.system.user.mapper.SysUserIdentityMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:用户管理——分页检索、新增(含建号即授权)、批量导入、修改、重置口令、停用/启用、逻辑删除、角色全量覆盖分配。
 * 关键口径:username 全表唯一且建后不可改,查重走无租户窄窗口(全表口径),撞库提示"登录名已存在";
 * 新增受租户 accountLimit 约束(锁 sys_tenant 行后计数,只拦新增不追认存量);
 * 删除同事务物理清 sys_user_role——人不在了授权就该空;
 * 自我保护:不允许停用或删除当前登录者自己,防管理员把自己锁在门外;
 * 也不允许停用或删除本租户最后一个启用的管理员——个人自锁只是自己进不来,整租户失去管理员就没人能授权、能把人加回来。
 * 数据权限:列表查询按当前登录者 data_scope 开窗过滤;详情、档案修改、停用、删除、重置口令、强制下线、
 * 分配角色七类定点操作必须过 requireUserInScope 闸(目标用户在可见集内);建号与调岗还需目标组织可授权。
 * 分配的角色要过两道闸(resolveGrantable):数据档位不得宽于操作者自身最宽档,角色展开出的权限码
 * 还必须 ⊆ 操作者自己的码集——只判档位时,内置 admin 在本租户窗口内且档位不宽,窄权限者能一步自授满码。
 * 授权集变化/删号/停用启用会让该用户的 userPerms 与 userSession 缓存失效,停用与收权即时生效,不等令牌过期。
 * 上游:UserController;下游:sys_user/sys_user_role 写读、sys_org/sys_role 前置校验、sys_tenant 上限读取。
 */
@Service
public class UserService {

    /** 单次导入行数上限:导入是低频管理操作,超限引导分批而不是静默截断 */
    private static final int IMPORT_ROW_LIMIT = 1_000;

    /** 登录名口径,与 UserCreateRequest 的 @Pattern 同源 */
    private static final Pattern USERNAME_PATTERN = Pattern.compile("[A-Za-z0-9_.@-]+");

    /** 手机号口径,与 UserCreateRequest 的 @Pattern 同源(非空分支) */
    private static final Pattern PHONE_PATTERN = Pattern.compile("1[3-9]\\d{9}|0\\d{2,3}-?[1-9]\\d{6,7}");

    /** 邮箱口径,与 UserCreateRequest 的 @Email 同区间的轻量判定 */
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");

    /** 用户表读写 */
    private final SysUserMapper userMapper;

    /** 组织校验:归属必须是本租户状态正常的节点 */
    private final SysOrgMapper orgMapper;

    /** 角色校验:授权集必须全部落在本租户 */
    private final SysRoleMapper roleMapper;

    /** 授权关系读写 */
    private final SysUserRoleMapper userRoleMapper;

    /** 租户资料读:accountLimit 校验,ignore 表按当前租户显式取 */
    private final SysTenantMapper tenantMapper;

    /** 列表查询的当前登录者 data_scope 判定 */
    private final DataScopeService dataScopeService;

    /** 缓存点清出口:只在写真的发生之后、事务提交之后清 */
    private final CacheEvictor cacheEvictor;

    /** 第三方身份绑定读:用户详情只读展示;写入方在 auth 登录链(豁免表,tenant_id 不参与过滤) */
    private final SysUserIdentityMapper userIdentityMapper;

    /** 授权链的尺子:角色能否授出去按展开码集判,与 data_scope 档位是两道独立的闸 */
    private final UserPermissionService userPermissionService;

    public UserService(SysUserMapper userMapper, SysOrgMapper orgMapper, SysRoleMapper roleMapper,
                       SysUserRoleMapper userRoleMapper, SysTenantMapper tenantMapper,
                       DataScopeService dataScopeService, CacheEvictor cacheEvictor,
                       SysUserIdentityMapper userIdentityMapper,
                       UserPermissionService userPermissionService) {
        this.userMapper = userMapper;
        this.orgMapper = orgMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.tenantMapper = tenantMapper;
        this.dataScopeService = dataScopeService;
        this.cacheEvictor = cacheEvictor;
        this.userIdentityMapper = userIdentityMapper;
        this.userPermissionService = userPermissionService;
    }

    /**
     * 分页检索:四个筛选条件都是"没传即不限",按 userId 倒序让新建的在前。
     * 列表投影的 roleIds 恒传 null——授权集逐行回查就是 N+1,要看在详情里看。
     */
    public PageResult<UserVO> page(UserQuery query) {
        Page<SysUser> page = PageAssembler.from(query);
        DataScopeFilter scope = dataScopeService.currentFilterOrNull();
        IPage<SysUser> result = DataScopeContextHolder.filter(scope, () -> userMapper.selectPage(page,
                Wrappers.<SysUser>lambdaQuery()
                        .eq(query.orgId() != null, SysUser::getOrgId, query.orgId())
                        .like(notBlank(query.username()), SysUser::getUsername, query.username())
                        .like(notBlank(query.nickname()), SysUser::getNickname, query.nickname())
                        .eq(query.status() != null, SysUser::getStatus, query.status())
                        .orderByDesc(SysUser::getUserId)));
        return PageResult.of(result.getRecords().stream().map(u -> UserVO.of(u, null)).toList(),
                result.getTotal());
    }

    /** 详情比列表多带授权角色集:存在闸在前、可见闸在后,与写入口同序;回查后要拿到最终态 */
    public UserVO detail(Long userId) {
        SysUser user = requireUser(userId);
        requireUserInScope(userId);
        return UserVO.of(user, roleIdsOf(userId));
    }

    /**
     * 用户第三方绑定只读列表:存在闸在前、可见闸在后(与 detail 同序)——绑定表在豁免清单,
     * 必须先过这两道闸再查,防跨租户探测。按 create_time 升序(绑定先后),单人绑定行数个位数不分页。
     */
    public List<UserIdentityVO> identitiesOf(Long userId) {
        requireUser(userId);
        requireUserInScope(userId);
        return userIdentityMapper.selectList(Wrappers.<SysUserIdentity>lambdaQuery()
                        .eq(SysUserIdentity::getUserId, userId)
                        .orderByAsc(SysUserIdentity::getCreateTime))
                .stream().map(UserIdentityVO::of).toList();
    }

    /** 登录名占用查询:与建号查重同口径——withoutTenant 全表、deleted 行也算占用(唯一键终身占用);失焦即查的前端校验用 */
    public boolean usernameExists(String username) {
        return TenantContextHolder.withoutTenant(() -> userMapper.selectCount(
                Wrappers.<SysUser>lambdaQuery().eq(SysUser::getUsername, username))) > 0;
    }

    /**
     * 建号即授权:口令与角色的校验都排在写库之前,失败不留半截用户行。
     * 查重刻意走无租户窄窗口——登录名全表唯一(登录不选租户的代价),本租户查不出他租的占用。
     * 两道组织闸分工不同:requireUsableOrg 管"这个组织还在不在、开不开",
     * requireAssignableOrg 管"操作者有没有资格把人挂进去";后者只对组织档及以下有意义。
     * 口令不传即按 PasswordPolicy 随机生成,明文随响应返回一次、不落日志;
     * 明文只走到 BCrypt 这一行,之后任何地方都不再可逆;status 一律建为正常。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UserCreatedVO create(UserCreateRequest request) {
        String username = request.username().trim();
        if (usernameExists(username)) {
            throw BizException.badRequest("登录名已存在");
        }
        requirePhoneUniqueInTenant(request.phone(), null);
        // 管理员自输初始口令(P2-3):服务端不再代生成,PasswordPolicy 是唯一裁决
        String rawPassword = request.password();
        PasswordPolicy.validate(rawPassword);
        requireUsableOrg(request.orgId());
        requireAssignableOrg(request.orgId());
        checkAccountLimit();

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setNickname(request.nickname().trim());
        user.setPassword(BCrypt.hashpw(rawPassword));
        user.setEmail(request.email());
        user.setPhone(request.phone());
        user.setOrgId(request.orgId());
        user.setStatus(0);
        user.setRemark(request.remark());
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            // deleted 行仍占唯一键,登录名终身占用;数据库拦下时统一转业务拒绝
            throw BizException.badRequest("登录名已存在");
        }

        if (request.roleIds() != null && !request.roleIds().isEmpty()) {
            replaceRoles(user.getUserId(), resolveGrantable(request.roleIds()));
        }
        return new UserCreatedVO(user.getUserId());
    }

    /**
     * 导入模板:与导入同一张行头类空表导出,列名即口径,模板与解析永不漂移;
     * 文件不带示例数据,防止示例被照抄成真实账号。
     */
    public void importTemplate(HttpServletResponse response) throws IOException {
        ExcelExporter.write(response, "用户导入模板", UserImportRow.class, List.of());
    }

    /**
     * 批量导入:口令全批共用、组织全批共用(页面选定),文件只带五列档案,与新增用户的校验口径逐条对齐。
     * 语义是"全量校验、任一行不合法即整批不入库"——半截导入比整批拒绝更难善后,失败行逐行回报行号与原因,
     * 管理员改完再传;全部合法才进事务落库。
     * 与建号同口径的部分:username 查重走无租户窄窗口(全表口径,deleted 行也占)、组织过两道闸、
     * 状态一律建为正常、口令过 PasswordPolicy 后 BCrypt 落库(逐行独立加盐,绝不复用同一份密文);
     * 导入不授角色:角色批量映射易错,导入只管把人建进来,授权在页面上逐人/批量做。
     * 租户上限:与 checkAccountLimit 同一把 FOR UPDATE 锁,按"现有数 + 本批行数"一次判定,
     * 不逐行锁计数(千行导入逐行锁是把同一个事务里可一次算完的事拆成两千次查询)。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UserImportVO importUsers(InputStream input, String password, Long orgId) throws IOException {
        PasswordPolicy.validate(password);
        requireUsableOrg(orgId);
        requireAssignableOrg(orgId);
        List<UserImportRow> rows = ExcelImporter.read(input, UserImportRow.class, IMPORT_ROW_LIMIT);
        // 整行空白(尾部手滑多敲的空行)静默剔除;剩下的才是要导入的数据
        List<UserImportRow> effective = rows.stream()
                .filter(r -> notBlank(r.getUsername()) || notBlank(r.getNickname()))
                .toList();
        if (effective.isEmpty()) {
            throw BizException.badRequest("导入文件没有数据行,请按模板填写后上传");
        }

        List<UserImportVO.Failure> failures = new ArrayList<>();
        Set<String> seenUsernames = new HashSet<>();
        Set<String> seenPhones = new HashSet<>();
        List<UserImportRow> validRows = new ArrayList<>();
        List<Integer> validRowNums = new ArrayList<>();
        for (int i = 0; i < effective.size(); i++) {
            int rowNum = i + 2; // 第 1 行是表头,数据行号从 2 起,与 Excel 打开所见一致
            UserImportRow row = effective.get(i);
            String username = trimOrNull(row.getUsername());
            row.setUsername(username);
            String reason = usernameProblem(username, seenUsernames);
            if (reason == null) {
                String nickname = trimOrNull(row.getNickname());
                row.setNickname(nickname);
                reason = nickname == null ? "显示名为空"
                        : nickname.length() > 30 ? "显示名过长" : null;
            }
            if (reason == null) {
                String email = trimOrNull(row.getEmail());
                row.setEmail(email);
                reason = email != null && email.length() > 50 ? "邮箱过长"
                        : email != null && !EMAIL_PATTERN.matcher(email).matches() ? "邮箱格式不正确" : null;
            }
            if (reason == null) {
                String phone = trimOrNull(row.getPhone());
                row.setPhone(phone);
                if (phone != null) {
                    reason = !PHONE_PATTERN.matcher(phone).matches() ? "手机号格式不正确"
                            : !seenPhones.add(phone) ? "手机号在文件内重复" : null;
                }
            }
            if (reason == null) {
                String remark = trimOrNull(row.getRemark());
                row.setRemark(remark);
                reason = remark != null && remark.length() > 500 ? "备注过长" : null;
            }
            if (reason != null) {
                failures.add(new UserImportVO.Failure(rowNum, username == null ? "" : username, reason));
            } else {
                validRows.add(row);
                validRowNums.add(rowNum);
            }
        }
        // 批量查库的两道占用闸:登录名全表口径(withoutTenant,与建号查重同窗)、手机号本租户口径
        // (已删账号不占号,与 requirePhoneUniqueInTenant 同规)。逐文件各只查一次,不逐行打库。
        List<String> usernames = validRows.stream().map(UserImportRow::getUsername).toList();
        Set<String> takenUsernames = usernames.isEmpty() ? Set.of() : TenantContextHolder.withoutTenant(() ->
                        userMapper.selectList(Wrappers.<SysUser>lambdaQuery().in(SysUser::getUsername, usernames)))
                .stream().map(SysUser::getUsername).collect(java.util.stream.Collectors.toSet());
        List<String> phones = validRows.stream().map(UserImportRow::getPhone).filter(Objects::nonNull).toList();
        Set<String> takenPhones = phones.isEmpty() ? Set.of() : userMapper.selectList(
                        Wrappers.<SysUser>lambdaQuery().in(SysUser::getPhone, phones))
                .stream().map(SysUser::getPhone).collect(java.util.stream.Collectors.toSet());
        for (int i = 0; i < validRows.size(); i++) {
            UserImportRow row = validRows.get(i);
            String reason = null;
            if (takenUsernames.contains(row.getUsername())) {
                reason = "登录名已存在";
            } else if (row.getPhone() != null && takenPhones.contains(row.getPhone())) {
                reason = "该手机号已绑定本租户其他账号";
            }
            if (reason != null) {
                failures.add(new UserImportVO.Failure(validRowNums.get(i), row.getUsername(), reason));
            }
        }
        if (!failures.isEmpty()) {
            return new UserImportVO(0, failures);
        }
        checkAccountLimitFor(effective.size());
        for (UserImportRow row : effective) {
            SysUser user = new SysUser();
            user.setUsername(row.getUsername());
            user.setNickname(row.getNickname());
            user.setPassword(BCrypt.hashpw(password));
            user.setEmail(row.getEmail());
            user.setPhone(row.getPhone());
            user.setOrgId(orgId);
            user.setStatus(0);
            user.setRemark(row.getRemark());
            try {
                userMapper.insert(user);
            } catch (DuplicateKeyException e) {
                // 全表唯一键是最后一道闸:查重与插入之间的并发抢占(或已删行占用)由它兜住,整批回滚
                throw BizException.badRequest("登录名已存在: " + row.getUsername());
            }
        }
        return new UserImportVO(effective.size(), List.of());
    }

    /** 登录名行内三连闸:非空、格式长度、文件内重复;通过后追加全表占用查询 */
    private String usernameProblem(String username, Set<String> seenUsernames) {
        if (username == null) {
            return "登录名为空";
        }
        if (username.length() < 3 || username.length() > 30) {
            return "登录名长度需 3-30";
        }
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            return "登录名只允许字母、数字、下划线、点、@、连字符";
        }
        if (!seenUsernames.add(username)) {
            return "登录名在文件内重复";
        }
        return null;
    }

    /**
     * 租户账号上限的本批判定:与 checkAccountLimit 同一把租户行锁,一次算完"现有数 + 本批行数",
     * 上限为 null 即不限;同事务内重复拿同一行锁无额外开销。
     */
    private void checkAccountLimitFor(int batchSize) {
        Long tenantId = TenantContextHolder.get();
        if (tenantId == null) {
            return;
        }
        SysTenant tenant = tenantMapper.selectOne(Wrappers.<SysTenant>lambdaQuery()
                .eq(SysTenant::getTenantId, tenantId)
                .last("FOR UPDATE"));
        if (tenant == null || tenant.getAccountLimit() == null) {
            return;
        }
        long current = userMapper.selectCount(null);
        if (current + batchSize > tenant.getAccountLimit()) {
            throw BizException.badRequest("导入后账号数将超过租户上限:现有 " + current
                    + ",上限 " + tenant.getAccountLimit() + ",本批 " + batchSize);
        }
    }

    /**
     * 改档案:五列点改,username/password/status 不在射程——口令走重置、状态走 changeStatus,各有独立权限码。
     * 调岗同样过两道组织闸,与建号同口径。
     * 失效只按该用户一点清 userSession:登录快照里带着 nickname 与 orgName,不改这两样前端就会显示旧值;
     * 前推 token_version 与清 userPerms 都不必——资料变更既不影响会话资格,也不影响授权集。
     */
    @Transactional
    public void update(Long userId, UserUpdateRequest request) {
        SysUser user = requireUser(userId);
        requireUserInScope(userId);
        requirePhoneUniqueInTenant(request.phone(), userId);
        requireUsableOrg(request.orgId());
        requireAssignableOrg(request.orgId());
        userMapper.update(new SysUser(), Wrappers.<SysUser>lambdaUpdate()
                .set(SysUser::getNickname, request.nickname().trim())
                .set(SysUser::getEmail, request.email())
                .set(SysUser::getPhone, request.phone())
                .set(SysUser::getOrgId, request.orgId())
                .set(SysUser::getRemark, request.remark())
                .eq(SysUser::getUserId, user.getUserId()));
        cacheEvictor.evict("userSession", sessionKey(userId));
    }

    /**
     * 管理员重置口令:口令由服务端按 PasswordPolicy 随机生成,明文仅随本次响应返回一次,不落日志;
     * 与自助改密的差别只在"不验原密码",强度口径仍由 PasswordPolicy 单点把。
     * 前推 token_version 是刻意的——重置等于把该用户全部存量令牌一次作废,新口令只在新登录里生效。
     * 不清 userPerms:重置口令不动授权。
     */
    @Transactional
    public void resetPassword(Long userId, String newPassword) {
        SysUser user = requireUser(userId);
        requireUserInScope(userId);
        PasswordPolicy.validate(newPassword);
        userMapper.update(new SysUser(), Wrappers.<SysUser>lambdaUpdate()
                .set(SysUser::getPassword, BCrypt.hashpw(newPassword))
                .set(SysUser::getPasswordModifyTime, null)
                .setSql("token_version = token_version + 1")
                .eq(SysUser::getUserId, user.getUserId()));
        cacheEvictor.evict("userSession", sessionKey(userId));
    }

    /** 强制下线:令牌版本自增 + 快照失效,该用户存量令牌下一次请求即 401;不判自我,由调用方决定 */
    @Transactional
    public void forceLogout(Long userId) {
        requireUser(userId);
        requireUserInScope(userId);
        userMapper.update(new SysUser(), Wrappers.<SysUser>lambdaUpdate()
                .setSql("token_version = token_version + 1")
                .eq(SysUser::getUserId, userId));
        cacheEvictor.evict("userSession", sessionKey(userId));
    }

    /**
     * 停用/启用:状态翻转必然前推令牌版本,停用即刻切断存量会话,不等令牌自然过期。
     * 自我停用只能在这里显式拦:本人恒在可见集内( requireUserInScope 对自己放行),权限闸挡不住"停自己"。
     * 同状态提前返回,省掉一次无谓的写与令牌前推——否则重复点同一个状态会白踢人下线;
     * 它刻意排在可见闸之后,不可见的目标不能被"本来就是这状态"顺带放过。
     * 最后一个启用管理员的判断排在短路之后:已经是停用态再点停用,既无写入也无损失,不该被守卫拦成报错。
     * userPerms 与 delete/assignRoles 同面清掉:状态翻转后的鉴权一律重读授权集,不靠上一次的缓存。
     */
    @Transactional
    public void changeStatus(Long userId, int status) {
        SysUser user = requireUser(userId);
        if (status == 1 && Objects.equals(LoginUserContextHolder.userId(), userId)) {
            throw BizException.badRequest("不能停用自己的账号");
        }
        requireUserInScope(userId);
        if (Objects.equals(user.getStatus(), status)) {
            return;
        }
        if (status == 1) {
            requireNotLastEnabledAdmin(user, "停用");
        }
        userMapper.update(new SysUser(), Wrappers.<SysUser>lambdaUpdate()
                .set(SysUser::getStatus, status)
                .setSql("token_version = token_version + 1")
                .eq(SysUser::getUserId, userId));
        cacheEvictor.evict("userPerms", userId);
        cacheEvictor.evict("userSession", sessionKey(userId));
    }

    /**
     * 逻辑删用户 + 物理清授权同事务:授权关系不是历史。
     * 自己删自己与"删到只剩零个管理员"都在写之前拦:删完再校验没有回滚以外的退路。
     */
    @Transactional
    public void delete(Long userId) {
        SysUser user = requireUser(userId);
        if (Objects.equals(LoginUserContextHolder.userId(), userId)) {
            throw BizException.badRequest("不能删除自己的账号");
        }
        requireUserInScope(userId);
        requireNotLastEnabledAdmin(user, "删除");
        // 逻辑删后旧令牌仍可能落在其他节点缓存里,版本前推让最小快照之外的残留也失去会话资格
        userMapper.update(new SysUser(), Wrappers.<SysUser>lambdaUpdate()
                .setSql("token_version = token_version + 1")
                .eq(SysUser::getUserId, userId));
        userMapper.deleteById(userId);
        userRoleMapper.delete(Wrappers.<SysUserRole>lambdaQuery().eq(SysUserRole::getUserId, userId));
        cacheEvictor.evict("userPerms", userId);
        cacheEvictor.evict("userSession", sessionKey(userId));
    }

    /**
     * 全量覆盖:先删该用户全部授权再按新集插入,提交集即最终态。
     * 收权也是危险动作——提交集可以为空,于是"最后一个启用的管理员摘掉自己的 admin 角色"与删号/停号
     * 丢掉的是同一个东西:整租户的管理入口(再没人能分配角色,也没人能把人加回来,只能改库)。
     * 因此这里与删除/停用共用 requireNotLastEnabledAdmin 同一把闸。
     */
    @Transactional
    public void assignRoles(Long userId, List<Long> roleIds) {
        SysUser target = requireUser(userId);
        requireUserInScope(userId);
        requireNotLastEnabledAdmin(target, "收权");
        replaceRoles(userId, resolveGrantable(roleIds));
        cacheEvictor.evict("userPerms", userId);
        cacheEvictor.evict("userSession", sessionKey(userId));
    }

    /**
     * 解析并校验授权集,两道各自独立的闸:
     * ①档位闸——角色数据档位不得宽于操作者自身最宽档,防"仅本人档"的操作者借分配角色授出全部档角色;
     * ②码集闸——角色展开出的权限码必须 ⊆ 操作者自身码集,防"档位相同但菜单极窄"的自定义角色
     *   把内置 admin(展开即全集)授给自己,一步拿满全平台码。
     * ①只管行可见范围,②只管功能面;历史事故(B2-01)正是只有①——内置 admin 在本租户窗口内、
     * 档位也不宽于操作者,于是被当作"可授出"授给了窄权限的人。
     */
    private List<SysRole> resolveGrantable(List<Long> roleIds) {
        List<Long> distinct = roleIds == null ? List.of() : roleIds.stream()
                .filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return List.of();
        }
        List<SysRole> roles = roleMapper.selectBatchIds(distinct);
        if (roles.size() != distinct.size()) {
            throw BizException.badRequest("包含不存在或跨租户的角色");
        }
        Integer broadest = dataScopeService.operatorBroadestDataScope();
        if (broadest == null) {
            throw BizException.forbidden("当前登录人没有可用角色,不能分配角色");
        }
        Set<String> operatorCodes = userPermissionService.authoritiesOf(LoginUserContextHolder.userId());
        for (SysRole role : roles) {
            if (role.getDataScope() == null || role.getDataScope() < broadest) {
                throw BizException.forbidden("不能分配数据档位宽于自身权限的角色: " + role.getRoleName());
            }
            requireCodesCoveredByOperator(userPermissionService.authoritiesOfRole(role), operatorCodes,
                    role.getRoleName());
        }
        return roles;
    }

    /**
     * 码集闸的判定与文案:差集点名前若干个权限码,让操作者看见自己缺什么,而不是只拿到一句无权限。
     * 口径自带收敛:内置超管授出内置 admin 角色时两边码集相等,恒放行——"管理员加管理员"这条主流程不受影响。
     */
    private static void requireCodesCoveredByOperator(Set<String> target, Set<String> operator, String subject) {
        List<String> missing = target.stream().filter(code -> !operator.contains(code)).sorted().toList();
        if (missing.isEmpty()) {
            return;
        }
        String preview = String.join(", ", missing.subList(0, Math.min(5, missing.size())));
        throw BizException.forbidden("不能授出自身没有的权限: " + subject + " 携带 " + preview
                + (missing.size() > 5 ? " 等 " + missing.size() + " 项" : ""));
    }

    /**
     * 定点写的数据权限闸:目标用户必须在当前登录者 data_scope 的可见集内。
     * 自己天然在本人臂内,不受 create_by 口径限制(否则"仅本人档"会被自己不是自己创建而挡下);
     * 其余目标复用列表检索的同一口径(开窗计数),全部档返回 null 不设限。
     */
    private void requireUserInScope(Long userId) {
        if (Objects.equals(LoginUserContextHolder.userId(), userId)) {
            return;
        }
        DataScopeFilter scope = dataScopeService.currentFilterOrNull();
        if (scope == null) {
            return;
        }
        Long visible = DataScopeContextHolder.filter(scope, () -> userMapper.selectCount(
                Wrappers.<SysUser>lambdaQuery().eq(SysUser::getUserId, userId)));
        if (visible == null || visible == 0) {
            throw BizException.forbidden("目标用户不在当前数据权限范围内");
        }
    }

    /**
     * 最后一个启用的管理员不许删/停/收权:丢掉的不是一个账号,而是整租户的管理入口——再没人能分配角色,
     * 也没人能把人加回来,只能改库。三个入口(删除 :460、停用 :439、分配角色)共用本闸,动作词由调用方给。
     * 判定沿用语义 A 那把尺(isSuperAdmin)加"本人启用";别人的启用状态每次现查,不信缓存。
     * 数之前先锁租户行(与 checkAccountLimit 同一把锁):两个管理员同时互相停用时,不锁会各自数到
     * "还有一个"而双双放行,结果整租户零管理员。
     */
    private void requireNotLastEnabledAdmin(SysUser target, String action) {
        if (!Integer.valueOf(0).equals(target.getStatus())) {
            return;
        }
        // 先只看目标自己的角色:绝大多数删号/停号与管理员无关,不必为此把整张角色表读一遍
        List<Long> targetRoleIds = roleIdsOf(target.getUserId());
        if (targetRoleIds.isEmpty()) {
            return;
        }
        List<Long> adminRoleIds = roleMapper.selectBatchIds(targetRoleIds).stream()
                .filter(UserPermissionService::isSuperAdmin)
                .map(SysRole::getRoleId)
                .toList();
        if (adminRoleIds.isEmpty()) {
            return;
        }
        Long tenantId = TenantContextHolder.get();
        if (tenantId != null) {
            tenantMapper.selectOne(Wrappers.<SysTenant>lambdaQuery()
                    .eq(SysTenant::getTenantId, tenantId)
                    .last("FOR UPDATE"));
        }
        List<Long> others = userRoleMapper.selectList(Wrappers.<SysUserRole>lambdaQuery()
                        .in(SysUserRole::getRoleId, adminRoleIds))
                .stream().map(SysUserRole::getUserId)
                .filter(id -> !id.equals(target.getUserId()))
                .distinct()
                .toList();
        if (others.isEmpty() || userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                .in(SysUser::getUserId, others)
                .eq(SysUser::getStatus, 0)) == 0) {
            throw BizException.badRequest("不能" + action + "最后一个启用的管理员");
        }
    }

    /** 建号/调岗的组织闸:组织档操作者只能把人挂进自己可见的组织 */
    private void requireAssignableOrg(Long orgId) {
        if (!dataScopeService.canAssignOrg(orgId)) {
            throw BizException.forbidden("目标组织不在当前数据权限范围内");
        }
    }

    /**
     * 授权全量覆盖:先删干净再逐行插,单事务里完成,不会留下"删了没插"的空档。
     * 逐行 insert 而非批量:一个用户的角色是个位数,BaseMapper 也没有批量入口,不值得为此多开一层。
     * 入参必须已过 resolveGrantable,这里不再判租户与档位。
     */
    private void replaceRoles(Long userId, List<SysRole> roles) {
        userRoleMapper.delete(Wrappers.<SysUserRole>lambdaQuery().eq(SysUserRole::getUserId, userId));
        for (SysRole role : roles) {
            SysUserRole grant = new SysUserRole();
            grant.setUserId(userId);
            grant.setRoleId(role.getRoleId());
            userRoleMapper.insert(grant);
        }
    }

    /** 只回查角色 ID 集(UserVO 的 roleIds),名称由前端按角色字典映射,免得为展示再联表 */
    private List<Long> roleIdsOf(Long userId) {
        return userRoleMapper.selectList(Wrappers.<SysUserRole>lambdaQuery()
                        .eq(SysUserRole::getUserId, userId))
                .stream().map(SysUserRole::getRoleId).toList();
    }

    /** 存在性闸:每个定点入口的第一道,不存在即业务拒绝(跨租户的行本就查不到) */
    private SysUser requireUser(Long userId) {
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw BizException.badRequest("用户不存在");
        }
        return user;
    }

    /** 归属闸:组织要存在且启用;他租户的组织在租户窗口里查不到,统一按"组织不存在"拒 */
    private void requireUsableOrg(Long orgId) {
        SysOrg org = orgMapper.selectById(orgId);
        if (org == null) {
            throw BizException.badRequest("组织不存在");
        }
        if (Objects.equals(org.getStatus(), 1)) {
            throw BizException.badRequest("组织已停用,不能作为用户归属");
        }
    }

    /**
     * 租户内手机号查重:同一手机号在本租户只能绑一个账号(短信验证码登录的定位规则,设计 sms-login §2);
     * 跨租户可重复——查询带租户拦截器,天然只看本租户;空白即未绑定,放行。
     * 已删除的账号不占号:逻辑删的行不进计数,手机号随删除释放(与 username 终身占用的口径刻意不同)。
     * 包内可见:ProfileService 的自助改资料与建号/改档同规则,不复制第二份。
     */
    void requirePhoneUniqueInTenant(String phone, Long excludeUserId) {
        if (phone == null || phone.isBlank()) {
            return;
        }
        Long conflict = userMapper.selectCount(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getPhone, phone.trim())
                .ne(excludeUserId != null, SysUser::getUserId, excludeUserId));
        if (conflict > 0) {
            throw BizException.badRequest("该手机号已绑定本租户其他账号");
        }
    }

    /**
     * accountLimit 为 null 即不限;只拦新增,不追认存量。
     * 锁 sys_tenant 行再计数:selectCount 与 insert 之间不串行,并发建号能一起看到"还差一个"从而突破上限
     * (与存储配额同一口径);READ_COMMITTED 让拿锁方必见前一笔已提交的用户行。
     */
    private void checkAccountLimit() {
        Long tenantId = TenantContextHolder.get();
        if (tenantId == null) {
            return;
        }
        SysTenant tenant = tenantMapper.selectOne(Wrappers.<SysTenant>lambdaQuery()
                .eq(SysTenant::getTenantId, tenantId)
                .last("FOR UPDATE"));
        if (tenant == null || tenant.getAccountLimit() == null) {
            return;
        }
        long current = userMapper.selectCount(null);
        if (current >= tenant.getAccountLimit()) {
            throw BizException.badRequest("账号数已达租户上限");
        }
    }

    /** 快照键:(租户, 用户),与 UserSessionService 的 @Cacheable 同拼法;租户取自请求上下文,即目标用户所在租户 */
    private static String sessionKey(Long userId) {
        return CacheEvictor.tenantKey(TenantContextHolder.get(), userId);
    }

    /** 空白与 null 同义,都不参与拼句——否则一个空格会被当成真实的 like 条件 */
    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** 导入行的取值清洗:去首尾空白,空白与 null 同归一,后续校验只面对两种形态 */
    private static String trimOrNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
