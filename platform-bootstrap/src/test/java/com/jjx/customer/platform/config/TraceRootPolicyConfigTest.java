package com.jjx.customer.platform.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.jjx.customer.platform.config.TraceRootPolicyConfig.TraceRootPolicy;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.actuate.autoconfigure.observation.ObservationAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.opentelemetry.OpenTelemetryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.SpanProcessors;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerHttpObservationDocumentation;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * trace 采集范围的回归：只有白名单里的 HTTP 入口新开 trace，其余请求连同子 span 一起不产生（2026-12-05）。
 *
 * <p>背景是追踪列表被「没有入口的碎片」刷屏：共用的 otel-collector 丢掉 GET 请求的入口 span，子 span 却照常转发。
 * 所以这里重点验证两件事——白名单外的入口确实不导出，<b>它下面的子 span 也不导出</b>（只丢入口、留子 span 正是碎片），
 * 包括换到另一个线程以后接着开的子 span。</p>
 *
 * <p>装配部分用 Boot 真实的 tracing 自动配置 + 真实的 OpenTelemetry SDK 跑（只把导出器换成收集器、批处理换成同步导出），
 * 因为要证明的正是「本类的采样器和接收端 handler 取代了 Boot 的那两个 bean」。</p>
 */
class TraceRootPolicyConfigTest {

    private static final String CONTEXT_PATH = "/api/rag";

    // ---------- 白名单的匹配规则（纯逻辑） ----------

    @Test
    void 白名单按方法与路径前缀匹配() {
        TraceRootPolicy policy = TraceRootPolicy.of(List.of("POST /chat/stream", "/mcp", "get /docs/page/"));

        assertTrue(policy.traces("POST", "/chat/stream"));
        assertFalse(policy.traces("GET", "/chat/stream"), "写了方法就必须方法一致");
        assertTrue(policy.traces("GET", "/mcp"), "没写方法时任意方法都算");
        assertTrue(policy.traces("DELETE", "/mcp/admin/call"), "路径前缀按段延伸");
        assertFalse(policy.traces("POST", "/mcpx"), "前缀按段匹配，不误伤同前缀的路径");
        assertTrue(policy.traces("GET", "/docs/page"), "配置里末尾的斜杠不算");
        assertTrue(policy.traces("GET", "/docs/page/3"));
        assertFalse(policy.traces("GET", "/docs/pagex"));
    }

    @Test
    void 配置项无法识别时把有问题的项一起报出来() {
        try {
            TraceRootPolicy.of(List.of("POST /chat/stream", "chat/stream", "FETCH /x"));
            fail("应启动失败");
        } catch (IllegalStateException ex) {
            assertTrue(ex.getMessage().contains("chat/stream"), ex.getMessage());
            assertTrue(ex.getMessage().contains("FETCH /x"), ex.getMessage());
        }
    }

    @Test
    void 白名单为空时不做限制() {
        TraceRootPolicy policy = TraceRootPolicy.of(List.of());

        assertTrue(policy.traces("GET", "/docs/collections"));
    }

    // ---------- 装配与采样（真实 SDK） ----------

    @Test
    void 取代Boot的采样器与接收端handler() {
        this.run(fixture -> {
            Sampler sampler = fixture.context().getBean(Sampler.class);
            assertTrue(sampler.getDescription()
                            .startsWith("ParentBased{root:HttpRootPolicy{routes=[POST /chat/stream, /mcp]"),
                    sampler.getDescription());

            var receivers = fixture.context().getBeansOfType(PropagatingReceiverTracingObservationHandler.class);
            assertEquals(1, receivers.size(), "Boot 默认的接收端 handler 应让位");
            assertInstanceOf(TraceRootPolicyConfig.TraceRootReceiverHandler.class, receivers.values().iterator().next());

            assertNotNull(fixture.context().getBean(SdkTracerProvider.class));
        }, true);
    }

    @Test
    void 白名单内的入口连同子span一起导出() {
        this.run(fixture -> {
            Observation server = startRequest(fixture, "POST", "/chat/stream", null);
            child(fixture, server, "rag.retrieve").stop();
            childOnAnotherThread(fixture, server, "rag.channel.vector");
            server.stop();

            List<SpanData> spans = fixture.exporter().exported;
            assertEquals(3, spans.size(), String.valueOf(names(spans)));
            SpanData root = onlySpanOfKind(spans, SpanKind.SERVER);
            assertEquals("http post", root.getName());
            for (SpanData span : spans) {
                assertEquals(root.getTraceId(), span.getTraceId(), "子 span 必须挂在入口所在的 trace 上");
                if (span.getKind() != SpanKind.SERVER) {
                    assertEquals(root.getSpanId(), span.getParentSpanId(), "子 span 的父节点应是入口 span");
                }
            }
        }, true);
    }

    @Test
    void 白名单外的入口连同子span一起不导出() {
        this.run(fixture -> {
            // 页面加载时的典型请求：GET 列表接口，下面有几条 SQL
            Observation server = startRequest(fixture, "GET", "/docs/collections", null);
            child(fixture, server, "SELECT sa_doc_collection").stop();
            childOnAnotherThread(fixture, server, "SELECT sa_document");
            server.stop();

            assertTrue(fixture.exporter().exported.isEmpty(), "入口和它下面的子 span 都不应到达导出器");
        }, true);
    }

    @Test
    void 方法或路径不在白名单内的入口不导出() {
        this.run(fixture -> {
            startRequest(fixture, "PUT", "/chat/stream", null).stop();
            startRequest(fixture, "POST", "/mcpx", null).stop();
            startRequest(fixture, "POST", "/auth/login", null).stop();

            assertTrue(fixture.exporter().exported.isEmpty(), String.valueOf(names(fixture.exporter().exported)));
        }, true);
    }

    @Test
    void 只写路径的项对任意方法生效() {
        this.run(fixture -> {
            startRequest(fixture, "GET", "/mcp", null).stop();

            assertEquals(List.of("http get"), names(fixture.exporter().exported));
        }, true);
    }

    @Test
    void 不是HTTP入口的根span不受白名单限制() {
        this.run(fixture -> {
            // 后台入库链路里的模型调用：没有请求可以挂靠，自己就是根，但承载模型用量和费用
            Observation.createNotStarted("chat deepseek-chat", fixture.registry()).start().stop();

            assertEquals(List.of("chat deepseek-chat"), names(fixture.exporter().exported));
        }, true);
    }

    @Test
    void 带上游trace上下文的请求同样按白名单判定() {
        String sampled = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        String notSampled = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00";
        this.run(fixture -> {
            // 上游已采样的 GET：不能因为跟随上游就绕过白名单，否则入口被 collector 丢掉后又是一条碎片
            startRequest(fixture, "GET", "/docs/collections", sampled).stop();
            assertTrue(fixture.exporter().exported.isEmpty());

            // 白名单内的入口加入上游的 trace
            startRequest(fixture, "POST", "/chat/stream", sampled).stop();
            SpanData joined = onlySpanOfKind(fixture.exporter().exported, SpanKind.SERVER);
            assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", joined.getTraceId());
            assertEquals("00f067aa0ba902b7", joined.getParentSpanId());

            // 上游决定不采样的，照旧不采（尊重调用方的决定）
            int before = fixture.exporter().exported.size();
            startRequest(fixture, "POST", "/chat/stream", notSampled).stop();
            assertEquals(before, fixture.exporter().exported.size());
        }, true);
    }

    @Test
    void 采样概率照常生效() {
        this.run(fixture -> {
            startRequest(fixture, "POST", "/chat/stream", null).stop();

            assertTrue(fixture.exporter().exported.isEmpty(), "概率为 0 时白名单内的入口也不采");
        }, true, "management.tracing.sampling.probability=0.0");
    }

    @Test
    void 没配置白名单时不做限制() {
        this.run(fixture -> {
            Observation server = startRequest(fixture, "GET", "/docs/collections", null);
            child(fixture, server, "SELECT sa_doc_collection").stop();
            server.stop();

            assertEquals(2, fixture.exporter().exported.size(), String.valueOf(names(fixture.exporter().exported)));
        }, false);
    }

    @Test
    void 配置项无法识别时上下文启动失败() {
        CapturingExporter exporter = new CapturingExporter();
        runner(exporter, "management.tracing.sampling.probability=1.0",
                "telemetry.tracing.http-roots[0]=POST /chat/stream",
                "telemetry.tracing.http-roots[1]=/mcp", "telemetry.tracing.http-roots[2]=FETCH /x")
                .run(context -> {
                    assertNotNull(context.getStartupFailure(), "上下文应启动失败");
                    Throwable root = context.getStartupFailure();
                    while (root.getCause() != null) {
                        root = root.getCause();
                    }
                    assertTrue(root.getMessage().contains("FETCH /x"), root.getMessage());
                });
    }

    // ---------- 测试装置 ----------

    /** 收集导出的 span。配合 SimpleSpanProcessor 同步导出，断言时不用等批处理。 */
    static final class CapturingExporter implements SpanExporter {

        private final List<SpanData> exported = new CopyOnWriteArrayList<>();

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            exported.addAll(spans);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }

    private record Fixture(ApplicationContext context, ObservationRegistry registry, CapturingExporter exporter) {
    }

    /**
     * 用 Boot 的 tracing 自动配置起一个上下文，把 {@link TraceRootPolicyConfig} 当成用户配置放进去。
     *
     * @param withWhitelist 是否带默认的白名单（POST /chat/stream、/mcp）；false 用来验证「没配置时不做限制」
     * @param extraProperties 追加或覆盖的配置项
     */
    private void run(Consumer<Fixture> test, boolean withWhitelist, String... extraProperties) {
        CapturingExporter exporter = new CapturingExporter();
        // Boot 默认的采样概率是 0.1，测试里要全采，否则断言会随机失败
        List<String> properties = new ArrayList<>(List.of("management.tracing.sampling.probability=1.0"));
        if (withWhitelist) {
            properties.add("telemetry.tracing.http-roots[0]=POST /chat/stream");
            properties.add("telemetry.tracing.http-roots[1]=/mcp");
        }
        properties.addAll(List.of(extraProperties));
        runner(exporter, properties.toArray(new String[0])).run(context -> {
            if (context.getStartupFailure() != null) {
                throw new AssertionError("上下文启动失败", context.getStartupFailure());
            }
            test.accept(new Fixture(context, context.getBean(ObservationRegistry.class), exporter));
        });
    }

    private static ApplicationContextRunner runner(CapturingExporter exporter, String... properties) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ObservationAutoConfiguration.class,
                        OpenTelemetryAutoConfiguration.class, OpenTelemetryTracingAutoConfiguration.class,
                        MicrometerTracingAutoConfiguration.class))
                .withBean(SpanExporter.class, () -> exporter)
                .withBean(SpanProcessors.class, () -> SpanProcessors.of(List.of(SimpleSpanProcessor.create(exporter))))
                .withUserConfiguration(TraceRootPolicyConfig.class)
                .withPropertyValues(properties);
    }

    /** 模拟一次经过观测过滤器的请求：和 Spring 的 ServerHttpObservationFilter 用同一套文档与约定来建 observation。 */
    private static Observation startRequest(Fixture fixture, String method, String path, String traceparent) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, CONTEXT_PATH + path);
        request.setContextPath(CONTEXT_PATH);
        if (traceparent != null) {
            request.addHeader("traceparent", traceparent);
        }
        ServerRequestObservationContext serverContext =
                new ServerRequestObservationContext(request, new MockHttpServletResponse());
        DefaultServerRequestObservationConvention convention = new DefaultServerRequestObservationConvention();
        return ServerHttpObservationDocumentation.HTTP_SERVLET_SERVER_REQUESTS
                .observation(convention, convention, () -> serverContext, fixture.registry())
                .start();
    }

    private static Observation child(Fixture fixture, Observation parent, String name) {
        return Observation.createNotStarted(name, fixture.registry()).parentObservation(parent).start();
    }

    /** 换线程继续开的子 span：把入口 span 的上下文带到另一个线程，在那里不指定父 observation 直接开。 */
    private static void childOnAnotherThread(Fixture fixture, Observation parent, String name) {
        io.opentelemetry.context.Context captured;
        try (Observation.Scope ignored = parent.openScope()) {
            captured = io.opentelemetry.context.Context.current();
        }
        Throwable[] failure = new Throwable[1];
        Thread worker = new Thread(() -> {
            try (io.opentelemetry.context.Scope ignored = captured.makeCurrent()) {
                Observation.createNotStarted(name, fixture.registry()).start().stop();
            } catch (Throwable ex) {
                failure[0] = ex;
            }
        }, "child-span-worker");
        worker.start();
        try {
            worker.join(10_000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail("等待子线程被中断");
        }
        if (failure[0] != null) {
            fail("子线程里开 span 失败", failure[0]);
        }
    }

    private static List<String> names(List<SpanData> spans) {
        List<String> names = new ArrayList<>();
        for (SpanData span : spans) {
            names.add(span.getName());
        }
        return names;
    }

    private static SpanData onlySpanOfKind(List<SpanData> spans, SpanKind kind) {
        SpanData found = null;
        for (SpanData span : spans) {
            if (span.getKind() == kind) {
                assertNull(found, "同一种类型应只有一个 span: " + names(spans));
                found = span;
            }
        }
        assertNotNull(found, "缺少 " + kind + " 类型的 span: " + names(spans));
        return found;
    }
}
