package com.snail.platform.function.system.log.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.db.PageAssembler;
import com.snail.platform.framework.excel.ExcelExporter;
import com.snail.platform.framework.security.authority.AuthorityChecker;
import com.snail.platform.function.system.log.dto.LogCleanRequest;
import com.snail.platform.function.system.log.dto.LoginLogExportRow;
import com.snail.platform.function.system.log.dto.LoginLogQuery;
import com.snail.platform.function.system.log.dto.LoginLogVO;
import com.snail.platform.function.system.log.entity.SysLoginLog;
import com.snail.platform.function.system.log.mapper.SysLoginLogMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/**
 * 职责:登录日志服务面——分页筛选(用户名/IP/结果/时间范围)、xlsx 导出与历史清除;日志行由 auth 登录链写入,查询侧只读。
 * 租户钉死口径与 OperLogService 完全一致(ignore 表,边界只能由 Service 显式给):持有 platform:loginlog:all
 * 者可跨租户筛,其余锁本租户;tenant_id=0(登录链还没定位到用户就失败)的行只有平台侧看得见——它本就不属于任何租户。
 * 上游:LoginLogController;下游:SysLoginLogMapper、ExcelExporter。
 */
@Service
public class LoginLogService {

    /** 跨租户判定权限码,与操作日志同一口径 */
    private static final String PLATFORM_ALL = "platform:loginlog:all";

    /** 导出行数上限,超出拒绝 */
    private static final long EXPORT_ROW_LIMIT = 50_000L;

    /** 清除单批行数:与操作日志同口径,分批独立提交摊薄大表删除压力 */
    private static final int CLEAN_BATCH = 1_000;

    /** 登录日志表只读 */
    private final SysLoginLogMapper loginLogMapper;

    public LoginLogService(SysLoginLogMapper loginLogMapper) {
        this.loginLogMapper = loginLogMapper;
    }

    /**
     * 分页:谓词见 buildWrapper,按自增 ID 倒序——登录风暴里同毫秒的行也有确定次序。
     * 没有详情端点:本表无大字段,列表行就是全行。
     */
    public PageResult<LoginLogVO> page(LoginLogQuery query) {
        Page<SysLoginLog> page = PageAssembler.from(query);
        IPage<SysLoginLog> result = loginLogMapper.selectPage(page,
                buildWrapper(query).orderByDesc(SysLoginLog::getId));
        return PageResult.of(result.getRecords().stream().map(LoginLogVO::of).toList(), result.getTotal());
    }

    /**
     * 本人登录日志分页(个人中心):userId 恒由控制器从登录上下文传入,越权面不存在;
     * 该表在租户拦截器豁免清单,租户边界用 userId 全局唯一兜住——只见自己,不见同租户他人。
     * 查询参数只认 pageNum/pageSize,管理页那套筛选(用户名/IP/租户)在本人视角没有意义,一概不生效。
     */
    public PageResult<LoginLogVO> pageMine(LoginLogQuery query, Long userId) {
        Page<SysLoginLog> page = PageAssembler.from(query);
        IPage<SysLoginLog> result = loginLogMapper.selectPage(page,
                Wrappers.<SysLoginLog>lambdaQuery()
                        .eq(SysLoginLog::getUserId, userId)
                        .orderByDesc(SysLoginLog::getId));
        return PageResult.of(result.getRecords().stream().map(LoginLogVO::of).toList(), result.getTotal());
    }

    /** 导出:口径与操作日志导出一致——先数后取、超上限拒而不是截断,谓词与分页完全同构 */
    public void export(HttpServletResponse response, LoginLogQuery query) throws IOException {
        Long counted = loginLogMapper.selectCount(buildWrapper(query));
        if (counted > EXPORT_ROW_LIMIT) {
            throw BizException.badRequest("导出行数超过 5 万,请缩小时间范围");
        }
        List<SysLoginLog> rows = loginLogMapper.selectList(
                buildWrapper(query)
                        .orderByDesc(SysLoginLog::getId)
                        .last("LIMIT " + EXPORT_ROW_LIMIT));
        ExcelExporter.write(response, "登录日志", LoginLogExportRow.class,
                rows.stream().map(LoginLogExportRow::of).toList());
    }

    /**
     * 清除保留期之外的历史日志:时间列是 login_time,锚点恒为服务端时钟,三档保留期由白名单正则锁死;
     * 租户边界与分页同口径——平台侧不传 tenantId 即跨租户全量(含 tenant_id=0 的未定位行),
     * 其余租户只清得到本租户。分批独立提交、不挂长事务,返回实际删除行数。
     */
    public long clean(LogCleanRequest request) {
        LocalDateTime cutoff = cutoffOf(request.before());
        Long pinned = isPlatform() ? request.tenantId() : TenantContextHolder.get();
        return deleteLoop(() -> Wrappers.<SysLoginLog>lambdaQuery()
                .eq(pinned != null, SysLoginLog::getTenantId, pinned)
                .lt(SysLoginLog::getLoginTime, cutoff));
    }

    /**
     * 定时清理入口(LoginLogCleanupJob 调用):不依赖登录上下文,恒为跨租户全量删除
     * 保留期之前的日志(含 tenant_id=0 的未定位行)。本表在租户拦截器豁免清单与全局表清单,
     * 无租户谓词注入、永远住主库,平台级 job 在调度线程里跑不需要租户上下文。
     * 保留期复用同一份三档白名单口径,调度参数乱传一律拒绝——清除不可逆,面越窄越不容易误伤。
     */
    public long cleanBefore(String before) {
        LocalDateTime cutoff = cutoffOf(before);
        return deleteLoop(() -> Wrappers.<SysLoginLog>lambdaQuery()
                .lt(SysLoginLog::getLoginTime, cutoff));
    }

    /** 分批独立提交的删除循环:单批 CLEAN_BATCH 行,批间自动提交摊薄大表删除压力,返回实际删除行数 */
    private long deleteLoop(Supplier<LambdaQueryWrapper<SysLoginLog>> predicate) {
        long total = 0L;
        while (true) {
            int deleted = loginLogMapper.delete(predicate.get().last("LIMIT " + CLEAN_BATCH));
            total += deleted;
            if (deleted < CLEAN_BATCH) {
                return total;
            }
        }
    }

    /** 保留期 → 截止时间:1m 一个月 / 6m 半年 / 1y 一年;null/空串与其余非法值同口径拒绝,与 OperLogService 同一份三档口径 */
    private LocalDateTime cutoffOf(String before) {
        LocalDateTime now = LocalDateTime.now();
        return switch (before == null ? "" : before) {
            case "1m" -> now.minusMonths(1);
            case "6m" -> now.minusMonths(6);
            case "1y" -> now.minusYears(1);
            default -> throw BizException.badRequest("保留期仅支持 1m/6m/1y");
        };
    }

    /**
     * 谓词单点(分页/计数/列表三处共用)。租户边界就地钉:平台侧认请求 tenantId(不传即跨租户全量,
     * 传 0 专看"未定位到用户"那批),其余租户认自己的上下文——所以 tenant_id=0 的行在租户侧永远不可见。
     * 用户名与 IP 走 like、结果走 eq、时间 [beginTime, endTime] 闭区间;空串条件不拼进 SQL。
     */
    private LambdaQueryWrapper<SysLoginLog> buildWrapper(LoginLogQuery query) {
        Long pinned = isPlatform() ? query.tenantId() : TenantContextHolder.get();
        String username = query.username();
        String ip = query.ip();
        String scene = query.scene();
        return Wrappers.<SysLoginLog>lambdaQuery()
                .eq(pinned != null, SysLoginLog::getTenantId, pinned)
                .like(notBlank(username), SysLoginLog::getUsername, username)
                .like(notBlank(ip), SysLoginLog::getIp, ip)
                .eq(query.status() != null, SysLoginLog::getStatus, query.status())
                .eq(notBlank(scene), SysLoginLog::getScene, scene)
                .ge(query.beginTime() != null, SysLoginLog::getLoginTime, query.beginTime())
                .le(query.endTime() != null, SysLoginLog::getLoginTime, query.endTime());
    }

    private boolean isPlatform() {
        return AuthorityChecker.has(PLATFORM_ALL);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
