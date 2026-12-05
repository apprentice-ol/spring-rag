package com.jjx.customer.platform.auth.config;

import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import io.micrometer.context.ThreadLocalAccessor;

/**
 * 把 {@link CurrentUserHolder} 的当前用户身份接入 micrometer context-propagation。
 *
 * <p><b>职责</b>：使 {@code ContextPropagator.wrap(...)} 包装的任务在虚拟线程 / 线程池工作线程上
 * 能读到当前请求的 {@link AuthPrincipal}（业务后台任务按身份取数、审计日志带用户），任务结束后
 * 恢复原值（无残留），复用线程不串身份。</p>
 *
 * <p><b>协作</b>：注册于 {@link AuthContextPropagationConfiguration}；读写仍走
 * {@code CurrentUserHolder} 的静态 ThreadLocal，token 过滤器的 set / finally clear 口径不变。</p>
 *
 * <p><b>{@code setValue()}（无参）必须覆写</b>——包装任务结束后恢复"先前无身份"时走的就是这条
 * 链路，缺了会抛 IllegalStateException（写法对齐 ConversationContextAccessor）。</p>
 */
public final class CurrentUserContextAccessor implements ThreadLocalAccessor<AuthPrincipal> {

    public static final String KEY = "rag.currentUser";

    @Override
    public Object key() {
        return KEY;
    }

    @Override
    public AuthPrincipal getValue() {
        return CurrentUserHolder.get();
    }

    @Override
    public void setValue(AuthPrincipal value) {
        CurrentUserHolder.set(value);
    }

    @Override
    public void setValue() {
        CurrentUserHolder.clear();
    }
}
