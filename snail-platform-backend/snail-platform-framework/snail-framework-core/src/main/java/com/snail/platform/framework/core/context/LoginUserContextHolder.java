package com.snail.platform.framework.core.context;

/**
 * 当前登录人快照的请求级持有处:认证过滤器注入、请求收尾清理。
 * 是操作人信息的唯一来源(审计列、操作日志、自助操作保护),全平台不另设操作人 ThreadLocal。
 */
public final class LoginUserContextHolder {

    private static final ThreadLocal<LoginUser> LOGIN_USER = new ThreadLocal<>();

    private LoginUserContextHolder() {
    }

    /**
     * 注入当前登录人快照(认证过滤器调用)
     *
     * @param loginUser 登录人快照
     */
    public static void set(LoginUser loginUser) {
        LOGIN_USER.set(loginUser);
    }

    /**
     * @return 当前登录人快照,未认证线程为 null,调用方需自行判空
     */
    public static LoginUser get() {
        return LOGIN_USER.get();
    }

    /**
     * @return 当前登录人 ID,未认证线程为 null
     */
    public static Long userId() {
        LoginUser loginUser = LOGIN_USER.get();
        return loginUser == null ? null : loginUser.userId();
    }

    /** 清理快照,防止线程复用串台 */
    public static void clear() {
        LOGIN_USER.remove();
    }

    /**
     * 捕获当前登录人快照引用(LoginUser 本身不可变),供异步线程/未来的跨服务传播在提交点显式携带。
     *
     * @return 登录人快照,未认证线程为 null
     */
    public static LoginUser capture() {
        return LOGIN_USER.get();
    }

    /**
     * 在目标线程恢复快照;恢复方必须负责用后 clear(),避免线程复用串台。
     *
     * @param snapshot {@link #capture()} 产出的快照,可为 null
     */
    public static void restore(LoginUser snapshot) {
        if (snapshot == null) {
            LOGIN_USER.remove();
        } else {
            LOGIN_USER.set(snapshot);
        }
    }
}
