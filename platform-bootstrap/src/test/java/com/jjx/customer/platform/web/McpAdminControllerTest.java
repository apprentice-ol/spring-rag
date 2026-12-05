package com.jjx.customer.platform.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

class McpAdminControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 假工具：固定定义 + 固定返回（或抛异常），不依赖真实 MCP 基础设施 */
    private static ToolCallback fakeTool(String name, String description, String inputSchema, String returnValue) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                        .name(name)
                        .description(description)
                        .inputSchema(inputSchema)
                        .build();
            }

            @Override
            public String call(String toolInput) {
                return returnValue;
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ToolCallbackProvider> providerOf(ToolCallbackProvider provider) {
        ObjectProvider<ToolCallbackProvider> mock = Mockito.mock(ObjectProvider.class);
        when(mock.getIfAvailable()).thenReturn(provider);
        return mock;
    }

    private static McpAdminController.ToolCallRequest callRequest(String name, Map<String, Object> arguments) {
        McpAdminController.ToolCallRequest request = new McpAdminController.ToolCallRequest();
        request.setName(name);
        request.setArguments(arguments);
        return request;
    }

    @Test
    void tools列表汇总两个provider并标注来源() {
        ToolCallback knowledgeTool = fakeTool(
                "rag_search", "知识检索", "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}",
                "{\"success\":true}");
        ToolCallback observabilityTool = fakeTool(
                "oo_query_logs_by_trace", "日志精查", "{\"type\":\"object\"}", "{}");
        McpAdminController controller = new McpAdminController(
                providerOf(ToolCallbackProvider.from(knowledgeTool)),
                providerOf(ToolCallbackProvider.from(observabilityTool)),
                MAPPER, "secret-key", "/api/rag");

        Map<String, Object> body = controller.tools();

        assertEquals("/api/rag/mcp", body.get("endpoint"));
        assertEquals(Boolean.TRUE, body.get("authRequired"));
        assertEquals(2, body.get("count"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) body.get("tools");
        assertEquals(2, tools.size());
        assertEquals("rag_search", tools.get(0).get("name"));
        assertEquals("知识检索", tools.get(0).get("description"));
        assertEquals("knowledge", tools.get(0).get("source"));
        JsonNode schema = assertInstanceOf(JsonNode.class, tools.get(0).get("inputSchema"));
        assertEquals("object", schema.path("type").asText());
        assertEquals("oo_query_logs_by_trace", tools.get(1).get("name"));
        assertEquals("observability", tools.get(1).get("source"));
    }

    @Test
    void apiKey为空或provider缺失时列表照常返回() {
        McpAdminController controller = new McpAdminController(
                providerOf(null), providerOf(null), MAPPER, "   ", "/api/rag");

        Map<String, Object> body = controller.tools();

        assertEquals(Boolean.FALSE, body.get("authRequired"));
        assertEquals(0, body.get("count"));
        assertTrue(((List<?>) body.get("tools")).isEmpty());
    }

    @Test
    void call执行工具并回显结构化结果与耗时() {
        ToolCallback tool = fakeTool("rag_search", "知识检索", "{}", "{\"hits\":2,\"docs\":[\"a.pdf\"]}");
        McpAdminController controller = new McpAdminController(
                providerOf(ToolCallbackProvider.from(tool)), providerOf(null), MAPPER, "", "");

        Map<String, Object> arguments = new HashMap<>();
        arguments.put("query", "如何部署");
        ResponseEntity<Map<String, Object>> response = controller.call(callRequest("rag_search", arguments));

        assertEquals(200, response.getStatusCode().value());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(Boolean.TRUE, body.get("success"));
        assertEquals("rag_search", body.get("name"));
        assertInstanceOf(Number.class, body.get("durationMs"));
        JsonNode result = assertInstanceOf(JsonNode.class, body.get("result"));
        assertEquals(2, result.path("hits").asInt());
        assertFalse(body.containsKey("rawText"));
    }

    @Test
    void call非JSON返回时放进rawText() {
        ToolCallback tool = fakeTool("echo_tool", "回显", "{}", "纯文本返回");
        McpAdminController controller = new McpAdminController(
                providerOf(ToolCallbackProvider.from(tool)), providerOf(null), MAPPER, "", "");

        ResponseEntity<Map<String, Object>> response = controller.call(callRequest("echo_tool", Map.of()));

        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(Boolean.TRUE, body.get("success"));
        assertEquals("纯文本返回", body.get("rawText"));
        assertFalse(body.containsKey("result"));
    }

    @Test
    void call未找到工具返回400() {
        ToolCallback tool = fakeTool("rag_search", "知识检索", "{}", "{}");
        McpAdminController controller = new McpAdminController(
                providerOf(ToolCallbackProvider.from(tool)), providerOf(null), MAPPER, "", "");

        ResponseEntity<Map<String, Object>> response = controller.call(callRequest("no_such_tool", Map.of()));

        assertEquals(400, response.getStatusCode().value());
        assertEquals(Boolean.FALSE, response.getBody().get("success"));
        assertTrue(String.valueOf(response.getBody().get("error")).contains("未找到 MCP 工具"));
    }

    @Test
    void call工具抛异常时返回successFalse与错误信息() {
        ToolCallback brokenTool = new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("broken_tool").description("会炸的工具")
                        .inputSchema("{}").build();
            }

            @Override
            public String call(String toolInput) {
                throw new IllegalStateException("OpenObserve 连接失败");
            }
        };
        McpAdminController controller = new McpAdminController(
                providerOf(null), providerOf(ToolCallbackProvider.from(brokenTool)), MAPPER, "", "");

        ResponseEntity<Map<String, Object>> response = controller.call(callRequest("broken_tool", Map.of()));

        assertEquals(200, response.getStatusCode().value());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(Boolean.FALSE, body.get("success"));
        assertTrue(String.valueOf(body.get("error")).contains("工具调用失败"));
        assertInstanceOf(Number.class, body.get("durationMs"));
    }
}
