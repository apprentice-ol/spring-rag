package com.jjx.ai.llmobservability.backends.openobserve.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.ai.llmobservability.backends.TelemetryBackendsAutoConfiguration;
import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveQueryClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * OpenObserve 可观测性 MCP Server 自动装配：注册 {@link OpenObserveMcpTools} 与对应的
 * {@link ToolCallbackProvider}，供 Spring AI MCP Server 对外暴露及业务运维 Agent 消费。
 */
@AutoConfiguration(after = TelemetryBackendsAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.tool.method.MethodToolCallbackProvider")
@ConditionalOnBean(OpenObserveQueryClient.class)
@ConditionalOnProperty(prefix = "telemetry.openobserve.mcp", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class OpenObserveMcpAutoConfiguration {

    @Bean("openObserveMcpTools")
    public OpenObserveMcpTools openObserveMcpTools(OpenObserveQueryClient queryClient,
                                                   ObjectMapper objectMapper) {
        return new OpenObserveMcpTools(queryClient, objectMapper);
    }

    @Bean("observabilityMcpToolCallbackProvider")
    public ToolCallbackProvider observabilityMcpToolCallbackProvider(OpenObserveMcpTools openObserveMcpTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(openObserveMcpTools)
                .build();
    }
}
