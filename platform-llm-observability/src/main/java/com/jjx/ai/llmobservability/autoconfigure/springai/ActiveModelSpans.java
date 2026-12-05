package com.jjx.ai.llmobservability.autoconfigure.springai;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import org.springframework.ai.model.observation.ModelObservationContext;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进行中的模型调用登记簿，供 {@link SpringAiSpanShapeTracingHandler} 判定「这条出站 HTTP 是不是模型调用自己的传输请求」。
 *
 * <p>模型观测开始时登记 span、结束时移除。一个模型调用下面可能不止一条出站 HTTP：第一条是模型服务请求本身，
 * 后面的（如 Spring AI 内置工具调用）另有其事。所以除登记外还按先到先得认领传输请求——同一个模型 span 只认领一次，
 * 认领之后同一调用下的其它出站 HTTP 照常建 span。</p>
 *
 * <p><b>顺序要求</b>：本 handler 须排在 tracing handler 之后，{@code onStart} 里才取得到刚开出的模型 span。
 * Boot 先注册 tracing handler 的组合器、再注册未归类的 handler，天然满足；取不到时不登记，对应的出站 HTTP 按原样保留。</p>
 */
public final class ActiveModelSpans implements ObservationHandler<Observation.Context> {

    private final Set<String> spans = ConcurrentHashMap.newKeySet();
    private final Set<String> transportsClaimed = ConcurrentHashMap.newKeySet();

    @Override
    public boolean supportsContext(Observation.Context context) {
        return context instanceof ModelObservationContext<?, ?>;
    }

    @Override
    public void onStart(Observation.Context context) {
        Span span = modelSpan(context);
        if (span != null) {
            spans.add(key(span));
        }
    }

    @Override
    public void onStop(Observation.Context context) {
        Span span = modelSpan(context);
        if (span != null) {
            String key = key(span);
            spans.remove(key);
            transportsClaimed.remove(key);
        }
    }

    /** 该 span 是否是进行中的模型调用；传入空值或没有上下文的 span 时为否。 */
    public boolean isModelCall(Span span) {
        String key = key(span);
        return key != null && spans.contains(key);
    }

    /** 认领该模型调用的传输请求：模型调用进行中、且此前没认领过才成功。 */
    public boolean claimTransport(Span modelCall) {
        String key = key(modelCall);
        if (key == null || !spans.contains(key)) {
            return false;
        }
        return transportsClaimed.add(key);
    }

    /** 模型观测的 tracing 上下文里的 span；没有 tracing handler 跑在前面时为空。 */
    private static Span modelSpan(Observation.Context context) {
        TracingContext tracing = (TracingContext) context.get(TracingContext.class);
        return tracing == null ? null : tracing.getSpan();
    }

    /** span 的 trace / span id 组合键；span 或其上下文为空时为空。 */
    private static String key(Span span) {
        if (span == null) {
            return null;
        }
        TraceContext context = span.context();
        if (context == null) {
            return null;
        }
        return context.traceId() + "/" + context.spanId();
    }
}
