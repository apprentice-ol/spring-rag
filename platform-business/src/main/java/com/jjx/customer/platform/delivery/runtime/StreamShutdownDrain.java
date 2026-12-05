package com.jjx.customer.platform.delivery.runtime;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

/**
 * 停机 drain：滚动重启时把活动 SSE 流收尾，而不是被容器硬切。
 *
 * <p>时序依据：Spring 上下文 close 时 <b>先发布 {@link ContextClosedEvent}</b>、
 * 之后才执行 SmartLifecycle 停止链（含 web server 的 graceful shutdown drain）。
 * 所以本监听器先于「等存量请求排空」执行：这里把每条活动流按取消路径收尾
 * （dispose LLM 流停计费 + 部分回答落库 + 关 emitter，与「停止生成」同一套逻辑），
 * 随后 graceful shutdown 发现已无在途请求，可快速退出。</p>
 *
 * <p>配套配置：{@code server.shutdown: graceful} + {@code spring.lifecycle.timeout-per-shutdown-phase}。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StreamShutdownDrain implements ApplicationListener<ContextClosedEvent> {

    private final ActiveStreamRegistry activeStreamRegistry;

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        int cancelled = activeStreamRegistry.cancelAll("应用停机");
        if (cancelled > 0) {
            log.info("[停机 drain] 已收尾活动流 {} 条（部分回答落库后断开）", cancelled);
        }
    }
}
