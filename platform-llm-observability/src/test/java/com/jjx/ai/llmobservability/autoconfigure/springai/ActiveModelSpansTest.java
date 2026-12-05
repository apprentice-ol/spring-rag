package com.jjx.ai.llmobservability.autoconfigure.springai;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.observation.Observation;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.observation.ChatClientObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * 模型调用登记簿：模型观测开始时在册、结束后移除；传输请求按先到先得，一个模型调用只认领一次。
 * SpringAiSpanShapeTracingHandler 靠它判定「这条出站 HTTP 是不是模型调用自己的传输请求」。
 */
class ActiveModelSpansTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String OTHER_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4737";
    private static final String MODEL_SPAN_ID = "00f067aa0ba902b7";
    private static final String OTHER_SPAN_ID = "00f067aa0ba902b8";

    private final ActiveModelSpans activeModelSpans = new ActiveModelSpans();

    @Test
    void modelSpanIsTrackedBetweenStartAndStop() {
        Observation.Context model = modelObservationWithSpan(TRACE_ID, MODEL_SPAN_ID);
        Span modelSpan = spanOf(model);

        activeModelSpans.onStart(model);

        assertTrue(activeModelSpans.isModelCall(modelSpan), "模型 span 在册");
        assertFalse(activeModelSpans.isModelCall(span(TRACE_ID, OTHER_SPAN_ID)), "同 trace 的别的 span 不在册");
        assertFalse(activeModelSpans.isModelCall(span(OTHER_TRACE_ID, MODEL_SPAN_ID)), "别的 trace 的同号 span 不在册");
        assertFalse(activeModelSpans.isModelCall(null), "没有 span 时不算");

        activeModelSpans.onStop(model);

        assertFalse(activeModelSpans.isModelCall(modelSpan), "结束后移除");
    }

    @Test
    void transportIsClaimedOncePerModelCall() {
        Observation.Context model = modelObservationWithSpan(TRACE_ID, MODEL_SPAN_ID);
        Span modelSpan = spanOf(model);
        Span otherSpan = span(TRACE_ID, OTHER_SPAN_ID);

        assertFalse(activeModelSpans.claimTransport(modelSpan), "模型调用还没开始，认领不了");

        activeModelSpans.onStart(model);

        assertFalse(activeModelSpans.claimTransport(otherSpan), "不是模型调用的 span 认领不了");
        assertFalse(activeModelSpans.claimTransport(null), "没有 span 时不算");
        assertTrue(activeModelSpans.claimTransport(modelSpan), "模型调用下的第一条出站 HTTP 是它的传输请求");
        assertFalse(activeModelSpans.claimTransport(modelSpan), "同一个模型调用只认领一次，之后的出站 HTTP 照常建 span");

        activeModelSpans.onStop(model);

        assertFalse(activeModelSpans.claimTransport(modelSpan), "模型调用结束后不再认领");
    }

    @Test
    void nothingIsTrackedWithoutATracingContext() {
        // tracing handler 没跑在前面时 context 里没有 span：不登记、不抛异常
        Observation.Context model = ChatModelObservationContext.builder()
                .prompt(new Prompt("hi")).provider("deepseek").build();

        activeModelSpans.onStart(model);
        activeModelSpans.onStop(model);

        assertFalse(activeModelSpans.isModelCall(span(TRACE_ID, MODEL_SPAN_ID)));
    }

    @Test
    void spanWithoutContextIsNeverAModelCall() {
        Span contextless = mock(Span.class);

        assertFalse(activeModelSpans.isModelCall(contextless));
        assertFalse(activeModelSpans.claimTransport(contextless));
    }

    @Test
    void onlyModelContextsAreHandled() {
        assertTrue(activeModelSpans.supportsContext(ChatModelObservationContext.builder()
                .prompt(new Prompt("hi")).provider("deepseek").build()));
        assertFalse(activeModelSpans.supportsContext(ChatClientObservationContext.builder()
                .request(new ChatClientRequest(new Prompt("hi"), Map.of())).build()));
        assertFalse(activeModelSpans.supportsContext(new Observation.Context()));
    }

    private static Observation.Context modelObservationWithSpan(String traceId, String spanId) {
        Observation.Context model = ChatModelObservationContext.builder()
                .prompt(new Prompt("hi")).provider("deepseek").build();
        TracingContext tracing = new TracingContext();
        tracing.setSpan(span(traceId, spanId));
        model.put(TracingContext.class, tracing);
        return model;
    }

    private static Span spanOf(Observation.Context context) {
        TracingContext tracing = (TracingContext) context.get(TracingContext.class);
        return tracing == null ? null : tracing.getSpan();
    }

    private static Span span(String traceId, String spanId) {
        TraceContext traceContext = mock(TraceContext.class);
        when(traceContext.traceId()).thenReturn(traceId);
        when(traceContext.spanId()).thenReturn(spanId);
        Span span = mock(Span.class);
        when(span.context()).thenReturn(traceContext);
        return span;
    }
}
