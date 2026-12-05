package com.jjx.customer.platform.web;

import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveQueryClient;
import com.jjx.customer.platform.eval.controller.EvalController;
import com.jjx.customer.platform.ingestion.controller.IngestionController;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import com.jjx.customer.platform.prompt.controller.PromptController;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.LoginPrefillService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 系统能力探测：前端登录页 / 控制台据此展示「当前部署开启了哪些模块、MCP 端点在哪、登录页要不要
 * 默认填写普通用户账号」。
 *
 * <p>各模块按「容器里有没有对应 Bean」动态判定（平台各能力域模块固定在依赖里、其 Bean 由
 * 组件扫描装配，Bean 缺失即视为未启用）；business 模块特殊——{@code -DscaffoldOnly} 打包
 * 时它不在 classpath，必须用 {@code ClassUtils.isPresent} 探测类是否存在，
 * 引用类本身会直接 NoClassDefFoundError。</p>
 */
@RestController
@RequestMapping("/system")
@RequiredArgsConstructor
public class SystemBootstrapController {

    private static final String BUSINESS_CONFIG_CLASS = "com.jjx.customer.platform.business.engine.AgentEngineConfiguration";
    private static final String KNOWLEDGE_MCP_PROVIDER_BEAN = "knowledgeMcpToolCallbackProvider";
    private static final String OBSERVABILITY_MCP_PROVIDER_BEAN = "observabilityMcpToolCallbackProvider";

    private final ApplicationContext applicationContext;
    private final AuthProperties authProperties;
    private final LoginPrefillService loginPrefillService;

    @Value("${spring.application.name:customer-platform}")
    private String appName;

    @Value("${server.servlet.context-path:}")
    private String contextPath;

    @GetMapping("/bootstrap")
    public Map<String, Object> bootstrap() {
        boolean knowledgeMcp = applicationContext.containsBean(KNOWLEDGE_MCP_PROVIDER_BEAN);
        boolean observabilityMcp = applicationContext.containsBean(OBSERVABILITY_MCP_PROVIDER_BEAN);

        List<String> enabledModules = new ArrayList<>();
        if (hasBean(IngestionController.class)) {
            enabledModules.add("ingestion");
        }
        if (hasBean(RetrievalEngine.class) || knowledgeMcp) {
            enabledModules.add("knowledge");
        }
        if (hasBean(PromptController.class)) {
            enabledModules.add("prompt");
        }
        if (hasBean(EvalController.class)) {
            enabledModules.add("eval");
        }
        if (observabilityMcp || hasBean(OpenObserveQueryClient.class)) {
            enabledModules.add("observability");
        }
        if (knowledgeMcp || observabilityMcp) {
            enabledModules.add("mcp");
        }
        // business 只探类是否存在：scaffold 打包无该模块，直接引类会 NoClassDefFoundError
        if (ClassUtils.isPresent(BUSINESS_CONFIG_CLASS, applicationContext.getClassLoader())) {
            enabledModules.add("business");
        }

        int mcpToolsCount = countProviderTools(knowledgeMcp, KNOWLEDGE_MCP_PROVIDER_BEAN)
                + countProviderTools(observabilityMcp, OBSERVABILITY_MCP_PROVIDER_BEAN);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authEnabled", authProperties.isEnabled());
        body.put("appName", appName);
        body.put("enabledModules", enabledModules);
        body.put("mcpEndpoint", contextPath + "/mcp");
        body.put("mcpToolsCount", mcpToolsCount);
        // 登录页默认填写的普通用户账号：只在 rag.auth.login-prefill=true 且配置的密码仍是当前密码时才带
        loginPrefillService.current().ifPresent(prefill -> {
            Map<String, Object> loginPrefill = new LinkedHashMap<>();
            loginPrefill.put("password", prefill.password());
            loginPrefill.put("username", prefill.username());
            body.put("loginPrefill", loginPrefill);
        });
        return body;
    }

    private boolean hasBean(Class<?> type) {
        return applicationContext.getBeanNamesForType(type).length > 0;
    }

    private int countProviderTools(boolean providerPresent, String providerBeanName) {
        if (!providerPresent) {
            return 0;
        }
        ToolCallbackProvider provider = applicationContext.getBean(providerBeanName, ToolCallbackProvider.class);
        ToolCallback[] callbacks = provider.getToolCallbacks();
        if (callbacks == null) {
            return 0;
        }
        return callbacks.length;
    }
}
