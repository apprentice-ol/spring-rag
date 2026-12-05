package com.jjx.ai.llmobservability.autoconfigure.springai;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationView;
import io.micrometer.observation.transport.SenderContext;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.handler.TracingObservationHandler.TracingContext;
import org.springframework.ai.chat.client.advisor.observation.AdvisorObservationContext;
import org.springframework.ai.chat.client.observation.ChatClientObservationContext;
import org.springframework.ai.model.observation.ModelObservationContext;

/**
 * Spring AI 调用链在 trace 里的形态：一次模型调用只留 {@code chat {model}} / {@code embedding {model}} 一层 span，
 * 它外面的框架层不再各占一层。
 *
 * <p><b>背景</b>（2026-12-05，一条对话 trace 71 个 span）：流式回答上是四层
 * {@code spring_ai chat_client → simple_logger → stream → chat deepseek-chat → http post}。前三层只是 ChatClient 和
 * Advisor 把请求往下传，最后一层是模型服务的 HTTP 请求本身；内容、token、耗时都在里面的 ChatModel span 上，
 * 根与入口 span 需要的模型名和用量另由 GenAiAttributePropagationSpanProcessor 补。</p>
 *
 * <p><b>外层包装为什么不能直接用谓词关掉</b>：Spring AI 流式路径上，每层观测的父观测是从 Reactor 上下文显式传给
 * 下一层的（{@code contextWrite(ctx -> ctx.put("micrometer.observation", observation))}），模型观测自己不开 scope。
 * 谓词拒绝后观测被换成全局 no-op，它里面没有 span，下游模型观测取不到父 span，另起一条 trace（2026-12-05 实测回归）。
 * 这里的做法是包装层观测照常存在、只是不开新 span——把父观测的 span 挂到它自己的 tracing 上下文上，
 * 父观测链不断，下游模型观测沿链取到的就是真实父 span（如 {@code rag.answer}）。包装层上的停止 / 异常 / 事件 /
 * scope 回调一并不落到 tracing 上，避免改动父 span。</p>
 *
 * <p><b>传输请求怎么认</b>：{@code http post} 这类发送端观测平时由 Boot 的发送端传播 handler 建 span、往请求头注入
 * trace 上下文。本类排在它之前，但只接管「模型调用自己的传输请求」，认法分两条路径，判定依据都是
 * {@link ActiveModelSpans}——
 * <ul>
 *   <li>流式调用：模型观测不开 scope，HTTP 观测在订阅阶段创建，线程上的当前 span 还是外层业务步骤；
 *     WebClient 把它的父观测显式设成了模型观测，所以看「是否挂在模型观测下」。</li>
 *   <li>同步调用：模型观测的 scope 开着，线程上的当前 span 就是模型 span。</li>
 * </ul>
 * 同一个模型调用只认领第一条：之后同一调用下的出站 HTTP（如内置工具调用）照常由发送端 handler 建 span、注入 trace 头。
 * 被接管的传输请求不建 span、也不注入 trace 头（模型服务端用不到）；{@code http.client.requests} 指标不受影响。</p>
 *
 * <p><b>排序与取代 Boot 默认 handler</b>：Boot 把所有 {@code TracingObservationHandler} 包进「取第一个支持该上下文者」
 * 的组合器（{@code ObservationHandler.FirstMatchingCompositeObservationHandler}），顺序取 bean 的 Order：接收端 1000、
 * 发送端 2000、Boot 默认 Integer.MAX_VALUE - 1000。本类排 {@value #ORDER}（接收端之后、发送端之前）：
 * 服务端请求仍由接收端处理；发送端观测只在被本类认领时才归本类，其余照旧落到发送端；其它观测落到本类的
 * {@code super.*}，行为与 Boot 默认 handler 一致。Boot 的默认 handler 带 {@code @ConditionalOnMissingBean}（按它自己的
 * 类型判定），本类是它的子类，装配后 Boot 不再创建默认 handler。装配顺序写死在
 * {@code SpringAiTelemetryAutoConfiguration} 的 {@code @AutoConfigureBefore} 上，不靠类名排序的巧合。</p>
 */
public class SpringAiSpanShapeTracingHandler extends DefaultTracingObservationHandler {

    /** 在 Boot 的 tracing handler 组里排在接收端（1000）之后、发送端（2000）之前。 */
    public static final int ORDER = 1500;

    /** 认领标记，放在观测上下文自己的键值表里（不进标签），随上下文回收。 */
    private static final String TRANSPORT = SpringAiSpanShapeTracingHandler.class.getName() + ".modelTransport";

    private final ActiveModelSpans activeModelSpans;

    public SpringAiSpanShapeTracingHandler(Tracer tracer, ActiveModelSpans activeModelSpans) {
        super(tracer);
        this.activeModelSpans = activeModelSpans;
    }

    /**
     * 发送端观测（{@code http post}、消息发送等）归 Boot 的发送端传播 handler，本类只在它是模型调用自己的传输请求时抢先。
     * Micrometer 派发每个回调前都会问一次，所以认领结果记在该上下文上，后续回调口径一致。
     */
    @Override
    public boolean supportsContext(Observation.Context context) {
        if (!(context instanceof SenderContext<?>)) {
            return super.supportsContext(context);
        }
        if (isModelTransport(context)) {
            return true;
        }
        if (!activeModelSpans.claimTransport(modelCallSpan(context))) {
            return false;
        }
        context.put(TRANSPORT, Boolean.TRUE);
        return true;
    }

    @Override
    public void onStart(Observation.Context context) {
        if (isWrapper(context)) {
            // 先取父 span、再建本层的 tracing 上下文：getParentSpan 见到本层已有 TracingContext 就直接返回它了
            Span parentSpan = getParentSpan(context);
            if (parentSpan == null) {
                // 没有显式父观测时（同步调用路径）线程上的当前 span 就是父；没有当前 span 时它返回 null，
                // 下游模型观测会退回按线程上下文取父
                parentSpan = getTracer().currentSpan();
            }
            getTracingContext(context).setSpan(parentSpan);
            return;
        }
        if (isModelTransport(context)) {
            // 传输请求并入模型 span：它的 tracing 上下文直接挂上模型 span，此后不再碰它
            getTracingContext(context).setSpan(modelCallSpan(context));
            return;
        }
        super.onStart(context);
    }

    @Override
    public void onStop(Observation.Context context) {
        if (!isPassThrough(context)) {
            super.onStop(context);
        }
    }

    @Override
    public void onError(Observation.Context context) {
        if (!isPassThrough(context)) {
            super.onError(context);
        }
    }

    @Override
    public void onEvent(Observation.Event event, Observation.Context context) {
        if (!isPassThrough(context)) {
            super.onEvent(event, context);
        }
    }

    @Override
    public void onScopeOpened(Observation.Context context) {
        if (!isPassThrough(context)) {
            super.onScopeOpened(context);
        }
    }

    @Override
    public void onScopeClosed(Observation.Context context) {
        if (!isPassThrough(context)) {
            super.onScopeClosed(context);
        }
    }

    @Override
    public void onScopeReset(Observation.Context context) {
        if (!isPassThrough(context)) {
            super.onScopeReset(context);
        }
    }

    /** 不建自己 span 的观测：Spring AI 的外层包装，和被认领的模型传输请求。 */
    private static boolean isPassThrough(Observation.Context context) {
        return isWrapper(context) || isModelTransport(context);
    }

    /** Spring AI 的外层包装观测：ChatClient 一层、Advisor 链上每个 advisor 一层。 */
    private static boolean isWrapper(Observation.Context context) {
        return context instanceof ChatClientObservationContext || context instanceof AdvisorObservationContext;
    }

    private static boolean isModelTransport(Observation.Context context) {
        Object claimed = context.get(TRANSPORT);
        return claimed == Boolean.TRUE;
    }

    /**
     * 这条出站 HTTP 所属的模型 span：流式调用里 HTTP 观测显式挂在模型观测下，取模型观测 tracing 上下文里的 span；
     * 否则（同步调用，模型观测的 scope 开着）线程上的当前 span 就是模型 span。都不满足时为空。
     */
    private Span modelCallSpan(Observation.Context context) {
        ObservationView parent = context.getParentObservation();
        if (parent != null && parent.getContextView() instanceof ModelObservationContext<?, ?>) {
            TracingContext tracing = (TracingContext) parent.getContextView().get(TracingContext.class);
            if (tracing != null && tracing.getSpan() != null) {
                return tracing.getSpan();
            }
        }
        return getTracer().currentSpan();
    }
}
