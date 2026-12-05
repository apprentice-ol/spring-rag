package com.jjx.customer.platform.common.auth;

/**
 * 当前认证主体的进程内持有器（ThreadLocal）。
 *
 * <p>写入方是 bootstrap 侧的 TokenAuthenticationFilter / McpApiKeyAuthenticationFilter：
 * 解析出 principal 后 set，请求结束前必须在 {@code finally} 里 {@link #clear()}——容器线程会
 * 复用，不清理会让下一个请求读到上一个请求的用户身份（水平越权 + 测试间串扰）。</p>
 */
public final class CurrentUserHolder {

    private static final ThreadLocal<AuthPrincipal> HOLDER = new ThreadLocal<>();

    private CurrentUserHolder() {
    }

    public static AuthPrincipal get() {
        return HOLDER.get();
    }

    public static void set(AuthPrincipal principal) {
        HOLDER.set(principal);
    }

    /** 请求结束时必须调用（容器线程复用，残留会串身份） */
    public static void clear() {
        HOLDER.remove();
    }
}
