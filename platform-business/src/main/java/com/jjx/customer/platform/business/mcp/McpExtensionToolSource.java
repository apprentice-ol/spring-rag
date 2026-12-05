package com.jjx.customer.platform.business.mcp;

import com.agentframework.engine.toolexecutor.Tool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MCP 扩展工具来源：把外部 MCP server 暴露的工具桥接成新内核 {@link Tool} 注册表条目。
 *
 * <p>开关与命名：{@code rag.chat.agent.mcp.enabled}（默认 false）、
 * {@code rag.chat.agent.mcp.tool-prefix}（默认 {@code mcp_}）。
 * 自动跳过同进程内置 MCP Server Provider（避免本地工具重复桥接注册）。</p>
 */
@Slf4j
@Component
public class McpExtensionToolSource {

    /** 内置 MCP Server 暴露给外部的 Provider Bean 名，不作为外部 MCP Client 扩展二次桥接。 */
    private static final Set<String> BUILTIN_SERVER_PROVIDERS = Set.of(
            "knowledgeMcpToolCallbackProvider",
            "observabilityMcpToolCallbackProvider");

    private final Map<String, ToolCallbackProvider> providerBeans;
    private final boolean enabled;
    private final String toolPrefix;

    public McpExtensionToolSource(Map<String, ToolCallbackProvider> providerBeans,
                                  @Value("${rag.chat.agent.mcp.enabled:false}") boolean enabled,
                                  @Value("${rag.chat.agent.mcp.tool-prefix:mcp_}") String toolPrefix) {
        this.providerBeans = providerBeans;
        this.enabled = enabled;
        this.toolPrefix = toolPrefix;
    }

    /** 全部外部 MCP 扩展工具（未启用/无外部 MCP client provider 时为空）。 */
    public List<Tool> tools() {
        if (!enabled || providerBeans == null || providerBeans.isEmpty()) {
            return List.of();
        }
        List<Tool> tools = new ArrayList<>();
        for (Map.Entry<String, ToolCallbackProvider> entry : providerBeans.entrySet()) {
            String beanName = entry.getKey();
            ToolCallbackProvider provider = entry.getValue();
            if (provider == null || BUILTIN_SERVER_PROVIDERS.contains(beanName)) {
                continue;
            }
            ToolCallback[] callbacks = provider.getToolCallbacks();
            if (callbacks == null) {
                continue;
            }
            for (ToolCallback callback : callbacks) {
                if (callback == null || callback.getToolDefinition() == null) {
                    continue;
                }
                tools.add(new McpExtensionTool(callback, toolPrefix));
            }
        }
        if (!tools.isEmpty()) {
            log.info("[MCP] 桥接 {} 个外部工具进框架注册表（前缀={}）", tools.size(), toolPrefix);
        }
        return tools;
    }
}
