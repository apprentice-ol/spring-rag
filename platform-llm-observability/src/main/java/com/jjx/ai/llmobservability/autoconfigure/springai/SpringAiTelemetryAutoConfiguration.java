package com.jjx.ai.llmobservability.autoconfigure.springai;

import com.jjx.ai.llmobservability.autoconfigure.TelemetryProperties;
import com.jjx.ai.llmobservability.observation.llm.LlmPricing;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

/**
 * Spring AI 可选适配：依赖 {@code org.springframework.ai:spring-ai-model}，宿主未引入时整类跳过。
 *
 * <p>拆成独立自动配置类，主配置类 {@code TelemetryAutoConfiguration} 的方法签名不再引用
 * Spring AI 类型，{@code @ConditionalOnMissingBean} 的返回类型推断不会因缺失类反射失败。</p>
 *
 * <p>类级条件用 {@code name} 而非类引用：直接注册配置类的路径（如测试 runner）以反射读取注解时，
 * 类引用会尝试加载缺失类型导致条件无法正确跳过；按名字判断在 ASM 与反射两条路径下都可靠。</p>
 *
 * <p><b>先于 Boot 的 tracing 自动配置装配</b>：{@link SpringAiSpanShapeTracingHandler} 是 Boot 默认
 * {@code DefaultTracingObservationHandler} 的子类，而 Boot 那个 bean 带 {@code @ConditionalOnMissingBean}
 * （按它自己的类型判定）。本类先装配，Boot 才看得到子类、不再创建默认 handler——默认 handler 始终只有一个，
 * 不会出现两个处理同一观测。按名字写类，宿主没有 actuator 自动配置时这里不受影响。</p>
 */
@AutoConfiguration
@AutoConfigureBefore(name = "org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration")
@ConditionalOnClass(name = "org.springframework.ai.chat.observation.ChatModelObservationContext")
public class SpringAiTelemetryAutoConfiguration {

    /**
     * Spring AI 存在时激活：把会话/pipeline 关联字段挂到 Spring AI 原生 gen_ai span。
     * 无 Spring AI 时该配置类整类跳过，不影响核心能力。
     */
    @Bean
    @ConditionalOnMissingBean(SpringAiConversationObservationFilter.class)
    public SpringAiConversationObservationFilter springAiConversationObservationFilter() {
        return new SpringAiConversationObservationFilter();
    }

    /**
     * Spring AI 1.1.x 的 completion 只写日志不写 span 属性，这里在 stop 时补写 gen_ai.completion。
     * 作为 ObservationHandler bean 由 Spring Boot 自动注册到 ObservationRegistry。
     */
    @Bean
    @ConditionalOnMissingBean(ChatModelCompletionObservationHandler.class)
    public ChatModelCompletionObservationHandler chatModelCompletionObservationHandler() {
        return new ChatModelCompletionObservationHandler();
    }

    /**
     * embedding observation 同样不写 IO：onStart 补 gen_ai.prompt（嵌入的文本）、
     * onStop 补 gen_ai.completion（向量形状摘要），让检索链路上的嵌入步骤可回看。
     */
    @Bean
    @ConditionalOnMissingBean(EmbeddingObservationHandler.class)
    public EmbeddingObservationHandler embeddingObservationHandler() {
        return new EmbeddingObservationHandler();
    }

    /**
     * LLM/embedding 成本估算：filter 在 stop 阶段先于 OTel 导出 handler 执行，keyValue 可落 span
     * （handler 后加的键因顺序问题不进 span，2026-10-12 实测）。
     */
    @Bean
    @ConditionalOnMissingBean(LlmCostObservationFilter.class)
    public LlmCostObservationFilter llmCostObservationFilter(TelemetryProperties telemetryProperties) {
        return new LlmCostObservationFilter(new LlmPricing(telemetryProperties.getPricing()));
    }

    /**
     * Spring AI 调用链在 trace 里的形态（2026-12-05）：外层包装不建 span，模型调用自己的 HTTP 传输请求并入模型 span，
     * 一次模型调用只留 {@code chat {model}} 一层。见 {@link SpringAiSpanShapeTracingHandler}。
     *
     * <p>单独放一个内部配置类并按类名设条件：ChatClient 类型在 spring-ai-client-chat 里、tracing handler 在
     * micrometer-tracing 里，宿主缺任一个时这组 bean 整组跳过，不影响上面的 filter / handler。</p>
     *
     * <p>这里的 bean 都不在创建期取 {@code ObservationRegistry}：Boot 给注册表装观测组件时会先实例化本组的 bean，
     * 那一刻回头取注册表就成环（2026-12-05 实测 APPLICATION FAILED TO START）。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.ai.chat.client.observation.ChatClientObservationContext",
            "org.springframework.ai.model.observation.ModelObservationContext",
            "io.micrometer.tracing.Tracer"})
    static class SpanShapeConfiguration {

        @Bean
        @ConditionalOnMissingBean(ActiveModelSpans.class)
        public ActiveModelSpans activeModelSpans() {
            return new ActiveModelSpans();
        }

        /**
         * 排在 Boot 接收端传播 handler 之后、发送端之前（见 {@link SpringAiSpanShapeTracingHandler#ORDER}）。
         * 宿主没有 Tracer bean 时（Boot 关掉了 tracing）接到 no-op tracer 上，这个 handler 形同虚设。
         */
        @Bean
        @Order(SpringAiSpanShapeTracingHandler.ORDER)
        @ConditionalOnProperty(prefix = "telemetry.springai", name = "collapse-model-call-spans",
                havingValue = "true", matchIfMissing = true)
        @ConditionalOnMissingBean(SpringAiSpanShapeTracingHandler.class)
        public SpringAiSpanShapeTracingHandler springAiSpanShapeTracingHandler(ObjectProvider<Tracer> tracer,
                ActiveModelSpans activeModelSpans) {
            return new SpringAiSpanShapeTracingHandler(tracer.getIfAvailable(() -> Tracer.NOOP), activeModelSpans);
        }
    }
}