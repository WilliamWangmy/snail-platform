package com.snail.platform.framework.core.context;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 当前线程租户身份的唯一持有处:认证链注入,framework-db 租户拦截器与 framework-log 落库切面读取。
 * 另提供三类受控旁路窗口(关闭租户过滤 / 切指定租户 / 引擎回调租户),各有白名单用途,结束必恢复原状态。
 * 异步线程不自动带值,须在请求线程捕获后显式恢复。
 */
public final class TenantContextHolder {

    private static final Logger log = LoggerFactory.getLogger(TenantContextHolder.class);

    private static final ThreadLocal<Long> TENANT_ID = new ThreadLocal<>();

    private static final ThreadLocal<Boolean> BYPASS = ThreadLocal.withInitial(() -> false);

    private TenantContextHolder() {
    }

    /**
     * 注入当前线程租户身份(认证过滤器调用)
     *
     * @param tenantId 租户 ID
     */
    public static void set(Long tenantId) {
        TENANT_ID.set(tenantId);
    }

    /**
     * @return 当前线程租户 ID,未认证线程为 null(租户拦截器据此拒绝无租户的托管表查询)
     */
    public static Long get() {
        return TENANT_ID.get();
    }

    /**
     * @return 是否处于租户过滤旁路窗口
     */
    public static boolean isBypassed() {
        return BYPASS.get();
    }

    /**
     * 在无租户过滤的窄窗口内执行一段查询,结束(含异常)必恢复原状态。
     * 仅限:登录按全局唯一键定位用户、新增/改名按 username 全表查重、平台面跨租户检索。
     * 开窗落一条 debug 日志(调用点+当前租户),误用可事后追溯。
     *
     * @param action 窗口内执行的动作
     * @return 动作返回值
     */
    public static <T> T withoutTenant(java.util.function.Supplier<T> action) {
        boolean previous = BYPASS.get();
        BYPASS.set(true);
        if (log.isDebugEnabled()) {
            log.debug("租户过滤旁路窗口开启: tenantId={}, caller={}",
                    TENANT_ID.get(), StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                            .skip(1)
                            .map(StackWalker.StackFrame::getDeclaringClass)
                            .filter(clazz -> !clazz.equals(TenantContextHolder.class))
                            .findFirst()
                            .map(Class::getName)
                            .orElse("unknown")));
        }
        try {
            return action.get();
        } finally {
            BYPASS.set(previous);
        }
    }

    /**
     * 临时切到指定租户执行,结束(含异常)必恢复原租户。
     * 仅限平台侧"替目标租户读写"的动作:租户开通播种、通知与公告按收件租户落库、跨租户人员摘要、租户级会话失效。
     *
     * @param tenantId 目标租户 ID
     * @param action   目标租户下执行的动作
     * @return 动作返回值
     */
    public static <T> T asTenant(Long tenantId, java.util.function.Supplier<T> action) {
        return runAs(tenantId, action);
    }

    /**
     * 在指定租户身份下执行流程引擎回调,仅 framework-workflow 的租户桥可用
     * (引擎异步线程无请求上下文,租户 ID 由引擎侧反查,不接受调用方自选)。
     * 租户 ID 为空即拒绝:宁可失败也不让数据落错家。
     *
     * @param tenantId 引擎反查出的租户 ID,不可为 null
     * @param action   引擎回调
     * @return 回调返回值
     */
    public static <T> T runAsEngineTenant(Long tenantId, java.util.function.Supplier<T> action) {
        if (tenantId == null) {
            throw new IllegalStateException("引擎回调缺少租户上下文:目标流程实例的 tenantId 为空,拒绝执行");
        }
        return runAs(tenantId, action);
    }

    /**
     * 切换入口共用的租户换入换出
     *
     * @param tenantId 临时租户 ID
     * @param action   执行的动作
     * @return 动作返回值
     */
    private static <T> T runAs(Long tenantId, java.util.function.Supplier<T> action) {
        Long previous = TENANT_ID.get();
        TENANT_ID.set(tenantId);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                TENANT_ID.remove();
            } else {
                TENANT_ID.set(previous);
            }
        }
    }

    /** 清理租户身份与旁路标记,防止线程复用串台 */
    public static void clear() {
        TENANT_ID.remove();
        BYPASS.remove();
    }

    /**
     * 捕获当前线程的租户状态快照,供异步线程/未来的跨服务传播在提交点显式携带。
     *
     * @return 不可变快照(租户 ID + 旁路标记)
     */
    public static Snapshot capture() {
        return new Snapshot(TENANT_ID.get(), BYPASS.get());
    }

    /**
     * 在目标线程恢复快照;恢复方必须负责用后 clear(),避免线程复用串台。
     *
     * @param snapshot {@link #capture()} 产出的快照
     */
    public static void restore(Snapshot snapshot) {
        if (snapshot.tenantId() == null) {
            TENANT_ID.remove();
        } else {
            TENANT_ID.set(snapshot.tenantId());
        }
        BYPASS.set(snapshot.bypass());
    }

    /**
     * 租户状态不可变快照
     *
     * @param tenantId 捕获时的租户 ID,可为 null(未认证线程)
     * @param bypass   捕获时是否处于旁路窗口
     */
    public record Snapshot(Long tenantId, boolean bypass) {
    }
}
