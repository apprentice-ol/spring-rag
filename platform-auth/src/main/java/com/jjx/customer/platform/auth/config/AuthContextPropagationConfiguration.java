package com.jjx.customer.platform.auth.config;

import io.micrometer.context.ContextRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Configuration;

/**
 * 当前用户身份的跨线程传播装配（写法对齐 telemetry 的 ContextPropagationConfiguration）。
 *
 * <p><b>职责</b>：把 {@link CurrentUserContextAccessor} 注册进 micrometer {@link ContextRegistry}，
 * 使 {@code ContextPropagator.wrap(...)}（虚拟线程 / 线程池任务）能带上当前请求的
 * {@code AuthPrincipal}，任务结束后自动还原（复用线程不串身份）。</p>
 *
 * <p><b>协作</b>：bean 初始化时执行注册（早于业务提交后台任务）；telemetry 侧的
 * MDC / OTel / 对话上下文 accessor 由其自有装配注册，互不重复。</p>
 */
@Slf4j
@Configuration
public class AuthContextPropagationConfiguration implements InitializingBean {

    @Override
    public void afterPropertiesSet() {
        ContextRegistry.getInstance().registerThreadLocalAccessor(new CurrentUserContextAccessor());
        log.info("[AuthContextPropagation] CurrentUserContextAccessor 已注册, 跨线程任务可携带当前用户身份");
    }
}
