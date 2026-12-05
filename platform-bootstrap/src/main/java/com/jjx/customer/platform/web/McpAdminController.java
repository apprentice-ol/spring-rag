package com.jjx.customer.platform.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * MCP 管理台：让前端（管理员）查看内置 MCP 工具清单并直接试调工具，
 * 数据源就是容器里的两个 {@link ToolCallbackProvider}（knowledge / observability），
 * 与 MCP Server 对外暴露的工具完全同源。
 *
 * <p>两个 Provider 均经 {@link ObjectProvider} 可选注入——对应能力域未装配时列表里就没有
 * 这一路，不影响接口可用。本 Controller 挂在 {@code /mcp/admin} 下，走 JWT 管理员鉴权，
 * 不受 MCP Server API Key 管控。</p>
 */
@Slf4j
@RestController
@RequestMapping("/mcp/admin")
@PreAuthorize("hasAuthority('observe:mcp:admin')")
public class McpAdminController {

    private final ObjectProvider<ToolCallbackProvider> knowledgeProvider;
    private final ObjectProvider<ToolCallbackProvider> observabilityProvider;
    private final ObjectMapper objectMapper;
    private final String mcpApiKey;
    private final String contextPath;

    public McpAdminController(
            @Qualifier("knowledgeMcpToolCallbackProvider") ObjectProvider<ToolCallbackProvider> knowledgeProvider,
            @Qualifier("observabilityMcpToolCallbackProvider") ObjectProvider<ToolCallbackProvider> observabilityProvider,
            ObjectMapper objectMapper,
            @Value("${mcp.server.api-key:}") String mcpApiKey,
            @Value("${server.servlet.context-path:}") String contextPath) {
        this.knowledgeProvider = knowledgeProvider;
        this.observabilityProvider = observabilityProvider;
        this.objectMapper = objectMapper;
        String effectiveApiKey = "";
        if (mcpApiKey != null) {
            effectiveApiKey = mcpApiKey;
        }
        this.mcpApiKey = effectiveApiKey;
        String effectiveContextPath = "";
        if (contextPath != null) {
            effectiveContextPath = contextPath;
        }
        this.contextPath = effectiveContextPath;
    }

    /** 内置 MCP 工具清单（名称 / 描述 / 入参 schema / 来源能力域） */
    @GetMapping("/tools")
    public Map<String, Object> tools() {
        List<Map<String, Object>> tools = new ArrayList<>();
        int count = collectTools(knowledgeProvider, "knowledge", tools);
        count += collectTools(observabilityProvider, "observability", tools);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("endpoint", contextPath + "/mcp");
        body.put("authRequired", !mcpApiKey.isBlank());
        body.put("count", count);
        body.put("tools", tools);
        return body;
    }

    /** 试调工具：找到即执行并回显耗时与结果；工具不存在返回 400 */
    @PostMapping("/call")
    public ResponseEntity<Map<String, Object>> call(@RequestBody ToolCallRequest request) {
        String name = "";
        if (request.getName() != null) {
            name = request.getName().trim();
        }
        ToolCallback callback = findInProvider(knowledgeProvider, name);
        if (callback == null) {
            callback = findInProvider(observabilityProvider, name);
        }
        if (callback == null) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", false);
            body.put("error", "未找到 MCP 工具: " + name);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
        }

        String argsJson = "{}";
        if (request.getArguments() != null && !request.getArguments().isEmpty()) {
            try {
                argsJson = objectMapper.writeValueAsString(request.getArguments());
            } catch (JsonProcessingException e) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("success", false);
                body.put("error", "工具参数序列化失败: " + e.getOriginalMessage());
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
            }
        }

        long startNanos = System.nanoTime();
        Map<String, Object> body = new LinkedHashMap<>();
        try {
            String resultJson = callback.call(argsJson);
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            body.put("success", true);
            body.put("name", name);
            body.put("durationMs", durationMs);
            // 工具返回恒为 JSON；能解析就放 result（结构化），否则整体放 rawText（原始文本）
            try {
                body.put("result", objectMapper.readTree(resultJson));
            } catch (JsonProcessingException e) {
                body.put("rawText", resultJson);
            }
            return ResponseEntity.ok(body);
        } catch (Exception e) {
            // 工具执行失败（远端不可达 / 参数不合法等）：以 success=false 回显，管理台可直接展示
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log.warn("[MCP管理台] 工具 {} 调用失败: {}", name, e.getMessage());
            body.put("success", false);
            body.put("name", name);
            body.put("durationMs", durationMs);
            body.put("error", "工具调用失败: " + e.getMessage());
            return ResponseEntity.ok(body);
        }
    }

    private int collectTools(ObjectProvider<ToolCallbackProvider> provider, String source,
                             List<Map<String, Object>> tools) {
        ToolCallbackProvider toolProvider = provider.getIfAvailable();
        if (toolProvider == null) {
            return 0;
        }
        ToolCallback[] callbacks = toolProvider.getToolCallbacks();
        if (callbacks == null) {
            return 0;
        }
        for (ToolCallback callback : callbacks) {
            // inputSchema 本身是 JSON 字符串，解析成对象返回；解析失败原样回传字符串
            Object inputSchema;
            try {
                inputSchema = objectMapper.readTree(callback.getToolDefinition().inputSchema());
            } catch (JsonProcessingException e) {
                inputSchema = callback.getToolDefinition().inputSchema();
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", callback.getToolDefinition().name());
            item.put("description", callback.getToolDefinition().description());
            item.put("inputSchema", inputSchema);
            item.put("source", source);
            tools.add(item);
        }
        return callbacks.length;
    }

    private ToolCallback findInProvider(ObjectProvider<ToolCallbackProvider> provider, String name) {
        ToolCallbackProvider toolProvider = provider.getIfAvailable();
        if (toolProvider == null) {
            return null;
        }
        ToolCallback[] callbacks = toolProvider.getToolCallbacks();
        if (callbacks == null) {
            return null;
        }
        for (ToolCallback callback : callbacks) {
            if (callback.getToolDefinition().name().equals(name)) {
                return callback;
            }
        }
        return null;
    }

    @Data
    public static class ToolCallRequest {
        private String name;
        private Map<String, Object> arguments;
    }
}
