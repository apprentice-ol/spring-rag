package com.jjx.customer.platform.business.mcp;

import com.agentframework.engine.toolexecutor.Tool;
import com.agentframework.engine.toolexecutor.ToolInput;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MCP 桥接验证（新内核 Tool 契约）：命名前缀、schema 投影、参数序列化、错误回喂、跳过内置 MCP Server Provider。 */
class McpExtensionToolTest {

    private static ToolCallback callback(String name, AtomicReference<String> captured, boolean fail) {
        return new ToolCallback() {
            private final ToolDefinition definition = ToolDefinition.builder()
                    .name(name)
                    .description("外部日志检索")
                    .inputSchema("{\"type\":\"object\",\"properties\":{\"q\":{\"type\":\"string\"}},"
                            + "\"required\":[\"q\"]}")
                    .build();

            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                if (fail) {
                    throw new IllegalStateException("MCP 服务不可用");
                }
                captured.set(toolInput);
                return "外部命中 2 条";
            }
        };
    }

    @Test
    void 桥接为内核工具_名字带前缀_schema投影_参数序列化() {
        AtomicReference<String> captured = new AtomicReference<>();
        McpExtensionTool tool = new McpExtensionTool(callback("search_logs", captured, false), "mcp_");

        assertEquals("mcp_search_logs", tool.id());
        assertEquals("外部日志检索", tool.schema().description());
        assertTrue(tool.schema().parameterNames().contains("q"));
        assertTrue(tool.schema().requiredParameters().contains("q"));

        var result = tool.invoke(ToolInput.of(Map.of("q", "冲红")), null);

        assertTrue(result.success());
        assertEquals("外部命中 2 条", result.output());
        assertTrue(captured.get().contains("\"q\":\"冲红\""));
    }

    @Test
    void 外部工具抛错_转为失败结果不打断链路() {
        McpExtensionTool tool = new McpExtensionTool(callback("search_logs", new AtomicReference<>(), true), "mcp_");

        var result = tool.invoke(ToolInput.of(Map.of()), null);

        assertFalse(result.success());
        assertTrue(result.error().contains("MCP 服务不可用"));
    }

    @Test
    void 未启用返回空_启用时跳过内置ServerProvider只桥接外部Provider() {
        McpExtensionToolSource disabled = new McpExtensionToolSource(Map.of(), false, "mcp_");
        assertTrue(disabled.tools().isEmpty(), "未启用时不应桥接任何外部工具");

        Map<String, ToolCallbackProvider> providers = new LinkedHashMap<>();
        providers.put("knowledgeMcpToolCallbackProvider",
                ToolCallbackProvider.from(List.of(callback("knowledge_retrieve", new AtomicReference<>(), false))));
        providers.put("observabilityMcpToolCallbackProvider",
                ToolCallbackProvider.from(List.of(callback("query_trace", new AtomicReference<>(), false))));
        providers.put("externalMcpClientProvider",
                ToolCallbackProvider.from(List.of(callback("search_logs", new AtomicReference<>(), false))));

        McpExtensionToolSource enabled = new McpExtensionToolSource(providers, true, "mcp_");
        List<Tool> bridged = enabled.tools();
        assertEquals(1, bridged.size());
        assertEquals("mcp_search_logs", bridged.get(0).id());
    }
}
