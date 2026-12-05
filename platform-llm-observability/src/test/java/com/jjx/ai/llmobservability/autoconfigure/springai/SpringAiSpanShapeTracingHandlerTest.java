package com.jjx.ai.llmobservability.autoconfigure.springai;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationView;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.advisor.observation.AdvisorObservationContext;
import org.springframework.ai.chat.client.observation.ChatClientObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.observation.ClientRequestObservationContext;

/**
 * Spring AI 调用链 span 形态回归（2026-12-05）。
 *
 * <p>一次流式回答在瀑布里曾经是四层：{@code spring_ai chat_client → simple_logger → stream → chat deepseek-chat}，
 * 再加一层模型服务的 {@code http post}。本 handler 让外层包装和模型自己的 HTTP 请求不建 span，父观测链保持不断——
 * Spring AI 在流式路径上靠这条链给模型观测传父节点，直接用谓词关掉会让模型 span 另起一条 trace。</p>
 */
class SpringAiSpanShapeTracingHandlerTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String ANSWER_SPAN_ID = "00f067aa0ba902b7";
    private static final String MODEL_SPAN_ID = "00f067aa0ba902b9";
    private static final String OWN_SPAN_ID = "00f067aa0ba902c1";

    /** ChatClient / Advisor 观测的构造器要求请求非空。 */
    private static final ChatClientRequest CLIENT_REQUEST = new ChatClientRequest(new Prompt("hi"), Map.of());

    private final Tracer tracer = mock(Tracer.class);
    private final ActiveModelSpans activeModelSpans = new ActiveModelSpans();
    private final SpringAiSpanShapeTracingHandler handler = new SpringAiSpanShapeTracingHandler(tracer, activeModelSpans);

    /** 业务步骤 rag.answer 的 span：包装层的父。 */
    private final Span answerSpan = span(ANSWER_SPAN_ID);
    /** 模型调用 chat deepseek-chat 的 span。 */
    private final Span modelSpan = span(MODEL_SPAN_ID);
    private final Span ownSpan = span(OWN_SPAN_ID);

    // ---------- 外层包装 ----------

    @Test
    void wrapperReusesParentSpanInsteadOfStartingItsOwn() {
        // 流式路径：父观测（如 rag.answer）由 Spring AI 显式挂在包装层上，线程上没有当前 span
        Observation.Context chatClient = ChatClientObservationContext.builder().request(CLIENT_REQUEST).build();
        chatClient.setParentObservation(observationWith(answerSpan));

        handler.onStart(chatClient);

        verify(tracer, never()).nextSpan();
        verify(tracer, never()).nextSpan(any());
        assertSame(answerSpan, spanOf(chatClient));
    }

    @Test
    void wrapperChainResolvesToTheRealAncestor() {
        // chat_client 挂上父 span 后，它下面的 advisor 再取父观测，沿链拿到的仍是同一个真实父 span
        Observation.Context chatClient = ChatClientObservationContext.builder().request(CLIENT_REQUEST).build();
        chatClient.setParentObservation(observationWith(answerSpan));
        Observation.Context advisor = AdvisorObservationContext.builder()
                .advisorName("simple_logger").chatClientRequest(CLIENT_REQUEST).build();
        advisor.setParentObservation(observationOf(chatClient));

        handler.onStart(chatClient);
        handler.onStart(advisor);

        verify(tracer, never()).nextSpan();
        verify(tracer, never()).nextSpan(any());
        assertSame(answerSpan, spanOf(advisor));
    }

    @Test
    void wrapperWithoutParentObservationFallsBackToCurrentSpan() {
        // 同步调用路径：父观测没有显式挂上，线程上的当前 span 就是父
        when(tracer.currentSpan()).thenReturn(answerSpan);
        Observation.Context advisor = AdvisorObservationContext.builder()
                .advisorName("simple_logger").chatClientRequest(CLIENT_REQUEST).build();

        handler.onStart(advisor);

        verify(tracer, never()).nextSpan();
        assertSame(answerSpan, spanOf(advisor));
    }

    @Test
    void wrapperWithoutAnyParentStaysSpanless() {
        // 父观测、线程当前 span 都没有：tracing 上下文里留空，下游模型观测退回按线程上下文取父
        Observation.Context advisor = AdvisorObservationContext.builder()
                .advisorName("simple_logger").chatClientRequest(CLIENT_REQUEST).build();

        handler.onStart(advisor);

        verify(tracer, never()).nextSpan();
        verify(tracer, never()).nextSpan(any());
        assertNull(spanOf(advisor));
    }

    @Test
    void wrapperCallbacksNeverTouchTheParentSpan() {
        Observation.Context wrapper = AdvisorObservationContext.builder()
                .advisorName("simple_logger").chatClientRequest(CLIENT_REQUEST).build();
        wrapper.setParentObservation(observationWith(answerSpan));
        wrapper.setError(new IllegalStateException("advisor failed"));

        handler.onStart(wrapper);
        clearInvocations(answerSpan);
        handler.onEvent(Observation.Event.of("test", "test"), wrapper);
        handler.onScopeOpened(wrapper);
        handler.onScopeReset(wrapper);
        handler.onScopeClosed(wrapper);
        handler.onError(wrapper);
        handler.onStop(wrapper);

        // Boot 的 getParentSpan 自己会读一次线程当前 span（只读），这里不约束它；约束的是不碰父 span、不开 scope
        verifyNoInteractions(answerSpan);
        verify(tracer, never()).currentTraceContext();
    }

    // ---------- 模型调用与普通观测：行为同 Boot 默认 handler ----------

    @Test
    void modelObservationStillStartsAndEndsItsOwnSpan() {
        when(tracer.nextSpan()).thenReturn(ownSpan);
        Observation.Context model = ChatModelObservationContext.builder()
                .prompt(new Prompt("hi")).provider("deepseek").build();
        model.setName("chat deepseek-chat");

        handler.onStart(model);
        verify(ownSpan).start();
        assertSame(ownSpan, spanOf(model));

        handler.onStop(model);
        verify(ownSpan).name("chat deepseek-chat");
        verify(ownSpan).end();
    }

    @Test
    void plainObservationKeepsBootDefaultBehaviour() {
        Observation.Context plain = new Observation.Context();
        when(tracer.nextSpan()).thenReturn(ownSpan);

        assertTrue(handler.supportsContext(plain), "非发送端观测照常由本 handler 处理（它取代了 Boot 默认 handler）");
        handler.onStart(plain);
        assertSame(ownSpan, spanOf(plain));
        verify(ownSpan).start();
    }

    // ---------- 模型自己的 HTTP 请求 ----------

    @Test
    void streamingTransportUnderTheModelObservationIsClaimedAndSpanless() {
        // 流式路径：WebClient 把 HTTP 观测的父观测显式设成模型观测，线程上的当前 span 还是外层业务步骤
        Observation.Context model = startedModelObservation();
        Observation.Context transport = httpRequest();
        transport.setParentObservation(observationOf(model));

        assertTrue(handler.supportsContext(transport), "挂在模型观测下的第一条出站 HTTP 是模型自己的传输请求");
        // 认领时要读模型 span 的 id，这是登记簿的事；下面约束的是 handler 的各个回调都不碰模型 span
        clearInvocations(modelSpan);
        handler.onStart(transport);

        verify(tracer, never()).nextSpan();
        verify(tracer, never()).nextSpan(any());
        verify(tracer, never()).spanBuilder();
        assertSame(modelSpan, spanOf(transport), "传输请求并入模型 span：它的 tracing 上下文挂的就是模型 span");

        // 认领结果记在上下文上：之后每个回调前 Micrometer 还会再问一次，口径必须一致
        assertTrue(handler.supportsContext(transport));
        handler.onEvent(Observation.Event.of("test", "test"), transport);
        handler.onScopeOpened(transport);
        handler.onScopeReset(transport);
        handler.onScopeClosed(transport);
        handler.onError(transport);
        handler.onStop(transport);
        verifyNoInteractions(modelSpan);
        verify(tracer, never()).currentTraceContext();
    }

    @Test
    void laterHttpUnderTheSameModelCallIsLeftToBootSenderHandler() {
        // 同一模型调用下的第二条出站 HTTP（如内置工具调用）另有其事：不认领，照常由发送端 handler 建 span
        Observation.Context model = startedModelObservation();
        Observation.Context transport = httpRequest();
        transport.setParentObservation(observationOf(model));
        Observation.Context later = httpRequest();
        later.setParentObservation(observationOf(model));
        handler.supportsContext(transport);

        assertFalse(handler.supportsContext(later));
    }

    @Test
    void syncTransportUnderOpenModelScopeIsClaimedAndSpanless() {
        // 同步路径：HTTP 观测没有父观测，模型观测的 scope 开着，线程上的当前 span 就是模型 span
        startedModelObservation();
        when(tracer.currentSpan()).thenReturn(modelSpan);
        Observation.Context transport = httpRequest();

        assertTrue(handler.supportsContext(transport));
        handler.onStart(transport);

        verify(tracer, never()).nextSpan();
        verify(tracer, never()).spanBuilder();
        assertSame(modelSpan, spanOf(transport));
    }

    @Test
    void laterSyncHttpUnderTheSameModelCallIsLeftToBootSenderHandler() {
        startedModelObservation();
        when(tracer.currentSpan()).thenReturn(modelSpan);
        handler.supportsContext(httpRequest());

        assertFalse(handler.supportsContext(httpRequest()));
    }

    @Test
    void httpOutsideModelCallIsLeftToBootSenderHandler() {
        // 线程上没有当前 span
        assertFalse(handler.supportsContext(httpRequest()));
        // 当前 span 是业务步骤（模型调用还没开始）
        when(tracer.currentSpan()).thenReturn(answerSpan);
        assertFalse(handler.supportsContext(httpRequest()));
    }

    // ---------- 测试数据 ----------

    /** 一个已经开始的模型观测：tracing handler 已给它开出模型 span，登记簿也已登记。 */
    private Observation.Context startedModelObservation() {
        Observation.Context model = ChatModelObservationContext.builder()
                .prompt(new Prompt("hi")).provider("deepseek").build();
        TracingContext tracing = new TracingContext();
        tracing.setSpan(modelSpan);
        model.put(TracingContext.class, tracing);
        activeModelSpans.onStart(model);
        return model;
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

    /** 一个观测视图，它的 context 里挂着给定的 span（模拟已开始的父观测，如 rag.answer）。 */
    private static ObservationView observationWith(Span span) {
        Observation.Context parentContext = new Observation.Context();
        TracingContext tracing = new TracingContext();
        tracing.setSpan(span);
        parentContext.put(TracingContext.class, tracing);
        return observationOf(parentContext);
    }

    /** 一个观测视图，它的 context 就是给定的 context（模拟沿链再往上取）。 */
    private static ObservationView observationOf(Observation.Context context) {
        ObservationView view = mock(ObservationView.class);
        when(view.getContextView()).thenReturn(context);
        return view;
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
