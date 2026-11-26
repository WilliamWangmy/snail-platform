package com.snail.platform.function.system.user.controller;

import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.response.R;
import com.snail.platform.framework.log.BusinessType;
import com.snail.platform.framework.log.OperLog;
import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.function.system.user.dto.AssignRolesRequest;
import com.snail.platform.function.system.user.dto.UserCreateRequest;
import com.snail.platform.function.system.user.dto.UserCreatedVO;
import com.snail.platform.function.system.user.dto.UserImportVO;
import com.snail.platform.function.system.user.dto.ResetPasswordRequest;
import com.snail.platform.function.system.user.dto.UserIdentityVO;
import com.snail.platform.function.system.user.dto.UserQuery;
import com.snail.platform.function.system.user.dto.UserUpdateRequest;
import com.snail.platform.function.system.user.dto.UserVO;
import com.snail.platform.function.system.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 职责:用户管理入口——分页、详情、新增、批量导入、修改、重置口令、停用/启用、删除、角色全量覆盖分配;作用域本租户。
 * 上游:用户管理页面;下游:UserService。出参一律走 UserVO,密文在类型层面出不了门。
 */
@Tag(name = "用户管理")
@Validated
@RestController
@RequestMapping("/system/user")
public class UserController {

    /** 用户业务服务 */
    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @PreAuthorize("hasAuthority('system:user:list')")
    @Operation(summary = "用户分页列表")
    @GetMapping("/page")
    public R<PageResult<UserVO>> page(@Valid UserQuery query) {
        return R.ok(userService.page(query));
    }

    @PreAuthorize("hasAuthority('system:user:list')")
    @Operation(summary = "用户详情(含授权角色集)")
    @GetMapping("/{userId}")
    public R<UserVO> detail(@PathVariable Long userId) {
        return R.ok(userService.detail(userId));
    }

    @PreAuthorize("hasAuthority('system:user:list')")
    @Operation(summary = "用户第三方绑定列表(只读,解绑换绑二期)")
    @GetMapping("/{userId}/identities")
    public R<List<UserIdentityVO>> identities(@PathVariable Long userId) {
        return R.ok(userService.identitiesOf(userId));
    }

    @PreAuthorize("hasAuthority('system:user:create')")
    @Operation(summary = "登录名占用查询(全表口径,含已删行;失焦即查用,保存时服务端仍会再拦)")
    @GetMapping("/username-exists")
    public R<Boolean> usernameExists(@RequestParam @NotBlank(message = "请输入登录名")
                                     @Size(min = 3, max = 30, message = "登录名长度 3-30")
                                     @Pattern(regexp = "[A-Za-z0-9_.@-]+", message = "登录名只允许字母、数字、下划线、点、@、连字符")
                                     String username) {
        return R.ok(userService.usernameExists(username));
    }

    @PreAuthorize("hasAuthority('system:user:create')")
    @Operation(summary = "新增用户(初始口令由管理员自输,服务端按 PasswordPolicy 校验;响应只回新用户ID)")
    @OperLog(module = "用户管理", businessType = BusinessType.INSERT)
    @PostMapping
    public R<UserCreatedVO> create(@Valid @RequestBody UserCreateRequest request) {
        return R.ok(userService.create(request));
    }

    @PreAuthorize("hasAuthority('system:user:import')")
    @Operation(summary = "下载用户导入模板(仅表头,列名即口径;与导入解析同一张行头类,永不漂移)")
    @GetMapping("/import-template")
    public void importTemplate(HttpServletResponse response) throws IOException {
        userService.importTemplate(response);
    }

    @PreAuthorize("hasAuthority('system:user:import')")
    @Operation(summary = "批量导入用户(口令与组织全批共用;全量校验,任一行不合法即整批不入库并逐行回报原因)")
    // recordParams=false:password 是裸 @RequestParam String,切面的 JSON 键脱敏吃不到它(见 B2-05)。
    // 参数名脱敏是主闸,这里是第二道:谁在何时导入多少行仍由 method/operator/url/结果条数留痕,不靠入参明文。
    @OperLog(module = "用户管理", businessType = BusinessType.IMPORT, recordParams = false)
    @PostMapping("/import")
    public R<UserImportVO> importUsers(@RequestParam("file") MultipartFile file,
                                       @RequestParam @NotBlank(message = "请输入初始密码")
                                       @Size(min = 8, max = 20, message = "密码长度需 8-20 位")
                                       String password,
                                       @RequestParam @NotNull(message = "请选择所属组织") Long orgId) throws IOException {
        return R.ok(userService.importUsers(file.getInputStream(), password, orgId));
    }

    @PreAuthorize("hasAuthority('system:user:update')")
    @Operation(summary = "修改用户")
    @OperLog(module = "用户管理", businessType = BusinessType.UPDATE)
    @PutMapping("/{userId}")
    public R<Void> update(@PathVariable Long userId, @Valid @RequestBody UserUpdateRequest request) {
        userService.update(userId, request);
        return R.ok(null);
    }

    @PreAuthorize("hasAuthority('system:user:reset-password')")
    @Operation(summary = "重置密码(新口令由管理员自输,服务端按 PasswordPolicy 校验并前推令牌版本)")
    @OperLog(module = "用户管理", businessType = BusinessType.UPDATE)
    @PutMapping("/{userId}/password")
    public R<Void> resetPassword(@PathVariable Long userId, @Valid @RequestBody ResetPasswordRequest request) {
        userService.resetPassword(userId, request.password());
        return R.ok(null);
    }

    @PreAuthorize("hasAuthority('system:user:update')")
    @Operation(summary = "停用/启用用户")
    @OperLog(module = "用户管理", businessType = BusinessType.UPDATE)
    @PutMapping("/{userId}/status")
    public R<Void> changeStatus(@PathVariable Long userId,
                                       @RequestParam @Min(value = 0, message = "状态取值 0/1")
                                       @Max(value = 1, message = "状态取值 0/1") int status) {
        userService.changeStatus(userId, status);
        return R.ok(null);
    }

    @PreAuthorize("hasAuthority('system:user:kick')")
    @Operation(summary = "强制下线(令牌版本自增,全设备生效)")
    @OperLog(module = "用户管理", businessType = BusinessType.UPDATE)
    @PostMapping("/{userId}/force-logout")
    public R<Void> forceLogout(@PathVariable Long userId) {
        if (Objects.equals(LoginUserContextHolder.userId(), userId)) {
            throw BizException.badRequest("不能强制下线自己");
        }
        userService.forceLogout(userId);
        return R.ok(null);
    }

    @PreAuthorize("hasAuthority('system:user:delete')")
    @Operation(summary = "删除用户(逻辑删,同事务清授权)")
    @OperLog(module = "用户管理", businessType = BusinessType.DELETE)
    @DeleteMapping("/{userId}")
    public R<Void> delete(@PathVariable Long userId) {
        userService.delete(userId);
        return R.ok(null);
    }

    @PreAuthorize("hasAuthority('system:user:assign-role')")
    @Operation(summary = "分配角色(全量覆盖)")
    @OperLog(module = "用户管理", businessType = BusinessType.UPDATE)
    @PutMapping("/{userId}/roles")
    public R<Void> assignRoles(@PathVariable Long userId, @Valid @RequestBody AssignRolesRequest request) {
        userService.assignRoles(userId, request.roleIds());
        return R.ok(null);
    }
}
