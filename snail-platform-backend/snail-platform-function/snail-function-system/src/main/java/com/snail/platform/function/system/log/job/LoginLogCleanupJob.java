package com.snail.platform.function.system.log.job;

import com.snail.platform.function.system.log.service.LoginLogService;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 职责:登录日志过期清理的调度入口——首个接入 xxl-job 的业务任务,复用 LoginLogService 的
 * 分批删除与三档保留期口径,不在 job 层再造第二套删除逻辑。
 * 上游:xxl-job 调度中心(任务参数 = 保留期 1m/6m/1y,留空取默认 6m);
 * 下游:LoginLogService.cleanBefore(跨租户全量删除,sys_login_log 住主库)。
 * 口径:防重复执行靠调度中心路由策略(建议 FIRST/轮询),不加 @JobLock——调度中心已保证
 * 同一时刻只派发一台;删除不可逆,保留期白名单在 Service 层拒绝乱传,job 层不做二次校验。
 */
@Component
public class LoginLogCleanupJob {

    /** 调度中心任务管理里登记用的 handler 名 */
    public static final String HANDLER = "loginLogCleanJob";

    /** 调度参数留空时的默认保留期:半年,与管理端清除端点的常用档位一致 */
    private static final String DEFAULT_RETENTION = "6m";

    private static final Logger log = LoggerFactory.getLogger(LoginLogCleanupJob.class);

    private final LoginLogService loginLogService;

    public LoginLogCleanupJob(LoginLogService loginLogService) {
        this.loginLogService = loginLogService;
    }

    /**
     * 保留期来源:调度中心任务参数 > 默认 6m;删除行数写回调度日志,平台侧无需翻应用日志对账。
     * 异常不上抛给调用方——xxl 执行器捕获后按失败口径落调度日志并支持重试。
     */
    @XxlJob(HANDLER)
    public void loginLogClean() {
        String param = XxlJobHelper.getJobParam();
        String before = param == null || param.isBlank() ? DEFAULT_RETENTION : param.trim();
        long deleted = loginLogService.cleanBefore(before);
        log.info("登录日志定时清理完成,保留期 {},删除 {} 行", before, deleted);
        XxlJobHelper.handleSuccess("保留期 " + before + ",删除 " + deleted + " 行");
    }
}
