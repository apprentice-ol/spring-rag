package com.jjx.ai.llmobservability.autoconfigure.springai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jjx.ai.llmobservability.autoconfigure.TelemetryProperties;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.handler.PropagatingSenderTracingObservationHandler;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import io.micrometer.tracing.propagation.Propagator;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.observation.ChatClientObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.actuate.autoconfigure.observation.ObservationAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.observation.ClientRequestObservationContext;

/**
 * Spring AI 观测装配的启动守护（2026-12-05）。
 *
 * <p>这一组 bean 出过三次问题，单测都没拦住：谓词 bean 在创建期取 {@code ObservationRegistry} 与 Boot 成环
 * （APPLICATION FAILED TO START）；handler 没排到 Boot 默认 tracing handler 前面，包装层照旧建 span；把包装层用谓词
 * 关掉后模型 span 另起一条 trace；以及 handler 排在 Boot 发送端 handler 之后，流式回答的 {@code http post} 轮不到它。
 * 这里把 Boot 的观测 / tracing 自动配置、传播用的 Propagator 和本项目的一起放进最小上下文真正启动，
 * 再经真实注册表发观测，直接看每个观测落到谁身上。</p>
 */
class SpringAiTelemetryAutoConfigurationWiringTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String ANSWER_SPAN_ID = "00f067aa0ba902b7";
    private static final String MODEL_SPAN_ID = "00f067aa0ba902b9";
    private static final String SENDER_SPAN_ID = "00f067aa0ba902c1";

    /** ChatClient 观测的构造器要求请求非空。 */
    private static final ChatClientRequest CLIENT_REQUEST = new ChatClientRequest(new Prompt("hi"), Map.of());

    private final Tracer tracer = mock(Tracer.class);
    private final Propagator propagator = mock(Propagator.class);
    /** 模型观测的 span（tracing handler 经 nextSpan 开的）。 */
    private final Span modelSpan = span(MODEL_SPAN_ID);
    /** Boot 发送端 handler 经 spanBuilder 开的 span。 */
    private final Span senderSpan = span(SENDER_SPAN_ID);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class,
                    MicrometerTracingAutoConfiguration.class, SpringAiTelemetryAutoConfiguration.class))
            .withBean(TelemetryProperties.class)
            .withBean(Tracer.class, () -> tracer)
            .withBean(Propagator.class, () -> propagator);

    @Test
    void spanShapeBeansStartWithoutBeanCycleAndReplaceTheBootDefault() {
        runner.run(context -> {
            assertNull(context.getStartupFailure(), "上下文必须能启动: " + context.getStartupFailure());
            assertEquals(1, context.getBeansOfType(ActiveModelSpans.class).size(), "模型调用登记簿必须且只能有一个");
            assertEquals(1, context.getBeansOfType(SpringAiSpanShapeTracingHandler.class).size(), "合并模型调用的 handler 必须且只能有一个");
            // Boot 的默认 handler 按类型 @ConditionalOnMissingBean：本项目的子类先装配，它就不再创建
            assertEquals(1, context.getBeansOfType(DefaultTracingObservationHandler.class).size(),
                    "默认 tracing handler 只能有一个，两个并存会争同一个观测");
            assertEquals(SpringAiSpanShapeTracingHandler.class,
                    context.getBean(DefaultTracingObservationHandler.class).getClass());
            // 发送端传播 handler 照常存在：http post 的建 span、注入 trace 头仍归它
            assertEquals(1, context.getBeansOfType(PropagatingSenderTracingObservationHandler.class).size());
        });
    }

    @Test
    void registryCollapsesWrappersAndModelTransportButLeavesOtherHttpToBootSender() {
        when(tracer.nextSpan()).thenReturn(modelSpan);
        when(tracer.nextSpan(any(Span.class))).thenReturn(modelSpan);
        Span.Builder builder = mock(Span.Builder.class);
        when(builder.kind(any())).thenReturn(builder);
        when(builder.setParent(any())).thenReturn(builder);
        when(builder.remoteServiceName(any())).thenReturn(builder);
        when(builder.remoteIpAndPort(any(), any(Integer.class))).thenReturn(builder);
        when(builder.start()).thenReturn(senderSpan);
        when(tracer.spanBuilder()).thenReturn(builder);

        runner.run(context -> {
            assertNull(context.getStartupFailure(), "上下文必须能启动: " + context.getStartupFailure());
            ObservationRegistry registry = context.getBean(ObservationRegistry.class);
            Span answerSpan = span(ANSWER_SPAN_ID);

            // 流式回答的第一层包装：Spring AI 显式给它挂了父观测（rag.answer，tracing 上下文里是它的 span）
            Observation.Context chatClient = ChatClientObservationContext.builder().request(CLIENT_REQUEST).build();
            Observation wrapper = start("spring_ai chat_client", chatClient, observationWith(answerSpan), registry);
            verify(tracer, never()).nextSpan();
            verify(tracer, never()).nextSpan(any());
            assertSame(answerSpan, spanOf(chatClient), "包装层不建 span，父 span 挂到它自己的 tracing 上下文上");

            // 下一层的模型观测：父观测是包装层，沿链拿到 rag.answer 的 span，自己照常建 span
            Observation.Context model = ChatModelObservationContext.builder()
                    .prompt(new Prompt("hi")).provider("deepseek").build();
            Observation modelObservation = start("chat", model, wrapper, registry);
            verify(tracer).nextSpan(answerSpan);
            verify(modelSpan).start();

            // 模型服务的 HTTP 请求：WebClient 把它的父观测显式设成模型观测 → 是模型自己的传输请求，不建 span
            start("http post", httpRequest(), modelObservation, registry);
            verify(tracer, never()).spanBuilder();
            verify(tracer, times(1)).nextSpan(any());
            assertSame(modelSpan, spanOf(model));

            // 模型调用之外的出站 HTTP：照旧由 Boot 发送端 handler 建 span、注入 trace 头
            start("http post", httpRequest(), null, registry);
            verify(tracer, times(1)).spanBuilder();
            verify(builder).kind(any());
            verify(builder).start();
            verify(propagator).inject(any(), any(), any());
            verify(tracer, times(1)).nextSpan(any());
        });
    }

    @Test
    void modelCallCollapsingCanBeSwitchedOff() {
        runner.withPropertyValues("telemetry.springai.collapse-model-call-spans=false").run(context -> {
            assertNull(context.getStartupFailure(), "上下文必须能启动: " + context.getStartupFailure());
            assertEquals(0, context.getBeansOfType(SpringAiSpanShapeTracingHandler.class).size(), "关掉后本项目的 handler 不装配");
            // Boot 的默认 handler 回来接管：包装层恢复成每层一个 span，模型服务的 http post 也重新出现
            DefaultTracingObservationHandler handler = context.getBean(DefaultTracingObservationHandler.class);
            assertEquals(DefaultTracingObservationHandler.class, handler.getClass(), "必须是 Boot 自己的默认 handler");
        });
    }

    @Test
    void withoutTracerBeanHandlerFallsBackToNoopTracer() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class,
                        MicrometerTracingAutoConfiguration.class, SpringAiTelemetryAutoConfiguration.class))
                .withBean(TelemetryProperties.class)
                .run(context -> {
                    assertNull(context.getStartupFailure(), "没有 Tracer bean 也要能启动: " + context.getStartupFailure());
                    // Boot 的 tracing 自动配置要求有 Tracer bean，整体不装配；本项目的 handler 接到 no-op tracer 上
                    assertEquals(1, context.getBeansOfType(SpringAiSpanShapeTracingHandler.class).size());
                });
    }

    /** 经真实注册表创建并开始一个观测；parent 为空表示没有显式父观测。 */
    private static Observation start(String name, Observation.Context context, Observation parent,
            ObservationRegistry registry) {
        Observation observation = Observation.createNotStarted(name, () -> context, registry).parentObservation(parent);
        observation.start();
        return observation;
    }

    private static ClientRequestObservationContext httpRequest() {
        ClientHttpRequest request = mock(ClientHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("https://api.example.invalid/v1/chat/completions"));
        return new ClientRequestObservationContext(request);
    }

    private static Span spanOf(Observation.Context context) {
        TracingContext tracing = (TracingContext) context.get(TracingContext.class);
        return tracing == null ? null : tracing.getSpan();
    }

    /** 一个观测，它的 context 里挂着给定的 span（模拟已开始的父观测，如 rag.answer）。 */
    private static Observation observationWith(Span span) {
        Observation.Context parentContext = new Observation.Context();
        TracingContext tracing = new TracingContext();
        tracing.setSpan(span);
        parentContext.put(TracingContext.class, tracing);
        Observation parent = mock(Observation.class);
        when(parent.getContextView()).thenReturn(parentContext);
        return parent;
    }

    private static Span span(String spanId) {
        TraceContext traceContext = mock(TraceContext.class);
        when(traceContext.traceId()).thenReturn(TRACE_ID);
        when(traceContext.spanId()).thenReturn(spanId);
        Span span = mock(Span.class);
        when(span.context()).thenReturn(traceContext);
        return span;
    }
}
