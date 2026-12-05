package com.jjx.customer.platform.config;

import io.micrometer.observation.transport.ReceiverContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.micrometer.tracing.propagation.Propagator;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.TracingProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

/**
 * trace 的采集范围：只有主链路的 HTTP 入口会新开一条 trace，其余请求整棵不产生 span（2026-12-05）。
 *
 * <p>背景：OpenObserve 的追踪列表被小 trace 刷屏——修复前 26 小时里约 7100 条 trace，带入口 span 的只有约 1500 条，
 * 其余约 5600 条是「没有入口的碎片」，每条里面只剩几条 SQL / 鉴权 span。原因是共用的 otel-collector 有一条
 * {@code filter/drop-noise} 规则：名字以 {@code http get } 开头的 span（也就是 GET 请求的入口 span）只要不带
 * {@code session.id} / {@code gen_ai.system} 就丢掉，但这个请求下面的子 span 照常转发。于是页面每刷新一次，
 * 就有几条只剩 SQL 的碎片进列表（curl 对照实验：{@code GET /docs/collections} 入口缺失，
 * 同一路径改成 HEAD / POST / 返回 405 时入口都在）。另外登录、系统管理、定时回收这些不属于主链路的请求
 * 也各占一条 trace。</p>
 *
 * <p>collector 是跨项目共用的，这里在应用侧收口，两处配合：</p>
 * <ul>
 *   <li><b>采样器</b>（{@link #traceRootPolicySampler}）：入口不在 {@code telemetry.tracing.http-roots} 里的
 *       HTTP 请求，入口 span 判为不采样；{@code ParentBased} 让它下面的子 span 跟随父级，于是整棵都不产生 span，
 *       不会再留下碎片。带上游传入 trace 上下文的请求同样按白名单判定。</li>
 *   <li><b>接收端 handler</b>（{@link #traceRootReceiverHandler}）：取代 Boot 的默认实现，只多做一件事——
 *       在入口 span 启动前把请求方法和路径交给采样器。必须在那一刻给：采样器只在 span 启动时被调用一次，
 *       而此时它拿不到路由——micrometer 桥先用空名字建 span、请求结束才改名带上路由，{@code RequestContextHolder}
 *       也还没绑定（观测过滤器排在它前面）。</li>
 * </ul>
 *
 * <p>不从 HTTP 入口开始的根 span（后台的模型调用、评测项 {@code eval.item} 等）不受白名单限制，照常按
 * {@code management.tracing.sampling.probability} 采样：它们承载模型用量和费用，不能丢。定时任务的观测
 * （{@code tasks.scheduled.execution}）在 {@code management.observations.enable.tasks=false} 里整类关掉。</p>
 *
 * <p>GET 请求不要加进白名单：collector 的 drop-noise 规则会丢掉 {@code http get …} 的入口 span，
 * 加进来只会重新留下无根的碎片。那条规则改掉以后再放开。</p>
 */
@Slf4j
@Configuration
@EnableConfigurationProperties({TraceRootProperties.class, TracingProperties.class})
public class TraceRootPolicyConfig {

    /**
     * 取代 Boot 的接收端 handler（它是 {@code @ConditionalOnMissingBean}，按类型判定）：顺序保持 Boot 原值，
     * 仍在发送端 handler 和兜底 handler 之前。
     */
    @Bean
    @Order(MicrometerTracingAutoConfiguration.RECEIVER_TRACING_OBSERVATION_HANDLER_ORDER)
    public PropagatingReceiverTracingObservationHandler<?> traceRootReceiverHandler(Tracer tracer, Propagator propagator) {
        return new TraceRootReceiverHandler(tracer, propagator);
    }

    /**
     * 取代 Boot 的 {@code otelSampler}（同样是 {@code @ConditionalOnMissingBean}）：外层 {@code ParentBased}
     * 与 Boot 一致，只把根采样器从「按 trace id 比例」换成「先过白名单、再按比例」。
     * 上游已采样的远端父级也交给同一个根采样器：否则带 trace 上下文的 GET 会绕过白名单，
     * 入口被 collector 丢掉以后又是一条碎片。上游未采样的照旧不采（尊重调用方的决定）。
     */
    @Bean
    @ConditionalOnMissingBean(Sampler.class)
    public Sampler traceRootPolicySampler(TracingProperties tracingProperties, TraceRootProperties properties) {
        TraceRootPolicy policy = TraceRootPolicy.of(properties.httpRoots());
        if (policy.routes().isEmpty()) {
            log.warn("[TraceRoot] telemetry.tracing.http-roots 未配置，HTTP 入口全部采集；"
                    + "共用的 otel-collector 会丢掉 GET 请求的入口 span，追踪列表里会出现没有入口的碎片");
        } else {
            log.info("[TraceRoot] HTTP 入口白名单 -> {}", policy.routes());
        }
        Sampler ratio = Sampler.traceIdRatioBased(tracingProperties.getSampling().getProbability());
        HttpRootPolicySampler root = new HttpRootPolicySampler(ratio, policy);
        return Sampler.parentBasedBuilder(root).setRemoteParentSampled(root).build();
    }

    /**
     * 入口 span 启动前记下的请求方法和路径。接收端 handler 在调用 {@code super.onStart} 前放入，
     * 采样器在同一次调用里取走，取不到说明这个入口 span 不是经过这里创建的。
     */
    static final class HttpRoot {

        private static final ThreadLocal<HttpRoot> PENDING = new ThreadLocal<>();

        private final String method;
        private final String path;

        private HttpRoot(String method, String path) {
            this.method = method;
            this.path = path;
        }

        static void set(String method, String path) {
            PENDING.set(new HttpRoot(method, path));
        }

        static HttpRoot take() {
            HttpRoot root = PENDING.get();
            PENDING.remove();
            return root;
        }

        static void clear() {
            PENDING.remove();
        }
    }

    /** 接收端 handler：只负责把「这是哪个请求」告诉采样器，建 span 的逻辑全部沿用 micrometer 的实现。 */
    static final class TraceRootReceiverHandler extends PropagatingReceiverTracingObservationHandler<ReceiverContext<?>> {

        TraceRootReceiverHandler(Tracer tracer, Propagator propagator) {
            super(tracer, propagator);
        }

        @Override
        public void onStart(ReceiverContext<?> context) {
            Object carrier = context.getCarrier();
            if (carrier instanceof HttpServletRequest request) {
                // 去掉上下文路径（/api/rag），白名单里写的是接口自己的路径
                String path = request.getRequestURI().substring(request.getContextPath().length());
                HttpRoot.set(request.getMethod(), path);
            }
            try {
                super.onStart(context);
            } finally {
                HttpRoot.clear();
            }
        }
    }

    /** 根采样器：HTTP 入口先过白名单，其余根 span 交给按比例采样。 */
    static final class HttpRootPolicySampler implements Sampler {

        private final Sampler ratio;
        private final TraceRootPolicy policy;

        HttpRootPolicySampler(Sampler ratio, TraceRootPolicy policy) {
            this.ratio = ratio;
            this.policy = policy;
        }

        @Override
        public SamplingResult shouldSample(Context parentContext, String traceId, String spanName, SpanKind spanKind,
                                           Attributes attributes, List<LinkData> parentLinks) {
            HttpRoot root = HttpRoot.take();
            if (spanKind == SpanKind.SERVER && root != null && !policy.traces(root.method, root.path)) {
                return SamplingResult.drop();
            }
            return ratio.shouldSample(parentContext, traceId, spanName, spanKind, attributes, parentLinks);
        }

        @Override
        public String getDescription() {
            return "HttpRootPolicy{routes=" + policy.routes() + ",then=" + ratio.getDescription() + "}";
        }
    }

    /**
     * HTTP 入口白名单。每一项是「方法 + 路径前缀」，方法可省略（省略时任意方法都算），写了则必须是标准 HTTP 方法
     * （拼错时启动就失败）；路径前缀按段匹配，{@code /mcp} 同时覆盖 {@code /mcp/admin/call}，但不会误伤 {@code /mcpx}。
     */
    record TraceRootPolicy(List<Route> routes) {

        static TraceRootPolicy of(List<String> entries) {
            if (entries == null || entries.isEmpty()) {
                return new TraceRootPolicy(List.of());
            }
            List<Route> routes = new ArrayList<>();
            List<String> invalid = new ArrayList<>();
            for (String entry : entries) {
                Route route = Route.parse(entry);
                if (route == null) {
                    invalid.add(entry);
                } else {
                    routes.add(route);
                }
            }
            if (!invalid.isEmpty()) {
                throw new IllegalStateException("telemetry.tracing.http-roots 里有无法识别的项（应形如"
                        + " \"POST /chat/stream\" 或 \"/mcp\"）: " + invalid);
            }
            return new TraceRootPolicy(List.copyOf(routes));
        }

        /** 白名单为空时不做限制（全部采集）。 */
        boolean traces(String method, String path) {
            for (Route route : routes) {
                if (route.matches(method, path)) {
                    return true;
                }
            }
            return routes.isEmpty();
        }

        record Route(String method, String path) {

            private static final Set<String> METHODS =
                    Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "TRACE", "CONNECT");

            /** 解析不了返回 null，由 {@link #of(List)} 汇总后一起报错。 */
            static Route parse(String entry) {
                String text = entry == null ? "" : entry.strip();
                String method = null;
                String path = text;
                int space = text.indexOf(' ');
                if (space > 0) {
                    method = text.substring(0, space).toUpperCase(Locale.ROOT);
                    path = text.substring(space + 1).strip();
                }
                if (!path.startsWith("/")) {
                    return null;
                }
                if (method != null && !METHODS.contains(method)) {
                    return null;
                }
                while (path.length() > 1 && path.endsWith("/")) {
                    path = path.substring(0, path.length() - 1);
                }
                return new Route(method, path);
            }

            boolean matches(String requestMethod, String requestPath) {
                if (method != null && !method.equalsIgnoreCase(requestMethod)) {
                    return false;
                }
                return path.equals(requestPath) || requestPath.startsWith(path + "/");
            }

            /** 写回配置里的样子，日志和采样器的描述里直接能看懂。 */
            @Override
            public String toString() {
                if (method == null) {
                    return path;
                }
                return method + " " + path;
            }
        }
    }
}
