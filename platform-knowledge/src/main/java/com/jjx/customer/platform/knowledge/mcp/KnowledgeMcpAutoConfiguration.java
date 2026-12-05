package com.jjx.customer.platform.knowledge.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.config.properties.ChatProperties;
import com.jjx.customer.platform.document.DocumentCatalog;
import com.jjx.customer.platform.knowledge.rag.RagContextAssembler;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * 知识能力域 MCP 工具自动装配：向 Spring 容器注册 {@link KnowledgeMcpTools} 与对应的
 * {@link ToolCallbackProvider}，供 Spring AI MCP Server 对外暴露，也供同进程业务模块经
 * {@code ToolCallback} 契约调用。
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "rag.mcp.knowledge", name = "enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeMcpAutoConfiguration {

    @Bean("knowledgeMcpTools")
    public KnowledgeMcpTools knowledgeMcpTools(
            RetrievalEngine retrievalEngine,
            RagContextAssembler ragContextAssembler,
            ChatProperties chatProperties,
            ObjectProvider<DocumentCatalog> documentCatalogProvider,
            ObjectMapper objectMapper,
            @Value("${rag.rerank.min-relevance-score:0.0}") double minRelevanceScore) {
        return new KnowledgeMcpTools(
                retrievalEngine,
                ragContextAssembler,
                chatProperties,
                documentCatalogProvider,
                objectMapper,
                minRelevanceScore);
    }

    @Bean("knowledgeMcpToolCallbackProvider")
    public ToolCallbackProvider knowledgeMcpToolCallbackProvider(KnowledgeMcpTools knowledgeMcpTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(knowledgeMcpTools)
                .build();
    }
}
