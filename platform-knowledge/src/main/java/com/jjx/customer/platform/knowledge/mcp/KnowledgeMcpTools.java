package com.jjx.customer.platform.knowledge.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.config.properties.ChatProperties;
import com.jjx.customer.platform.document.DocumentCatalog;
import com.jjx.customer.platform.knowledge.rag.RagContextAssembler;
import com.jjx.customer.platform.knowledge.retrieval.MultiChannelRetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalBudget;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievedChunk;
import com.jjx.customer.platform.knowledge.retrieval.SearchChannelResult;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 知识能力域标准 MCP 工具集（无 agent-core 依赖）。
 *
 * <p>同时服务于对外 MCP Server 协议暴露（供外部客户端/IDE/独立 Agent 进程调用）与同进程
 * 业务模块经 Spring AI {@code ToolCallback} 契约消费，所有返回值均序列化为结构化 JSON 字符串。</p>
 */
public class KnowledgeMcpTools {

    private final RetrievalEngine retrievalEngine;
    private final RagContextAssembler ragContextAssembler;
    private final ChatProperties chatProperties;
    private final ObjectProvider<DocumentCatalog> documentCatalogProvider;
    private final ObjectMapper objectMapper;
    private final double minRelevanceScore;

    public KnowledgeMcpTools(RetrievalEngine retrievalEngine,
                             RagContextAssembler ragContextAssembler,
                             ChatProperties chatProperties,
                             ObjectProvider<DocumentCatalog> documentCatalogProvider,
                             ObjectMapper objectMapper,
                             double minRelevanceScore) {
        this.retrievalEngine = retrievalEngine;
        this.ragContextAssembler = ragContextAssembler;
        this.chatProperties = chatProperties;
        this.documentCatalogProvider = documentCatalogProvider;
        this.objectMapper = objectMapper;
        this.minRelevanceScore = minRelevanceScore;
    }

    @Tool(name = "knowledge_retrieve",
            description = "在知识库中执行多通道混合检索（向量 + BM25 + RRF 融合 + 精排），"
                    + "返回带 [ref=N] 编号的命中片段、来源元数据、通道召回明细与观测摘要")
    public String knowledgeRetrieve(
            @ToolParam(description = "检索查询词") String query,
            @ToolParam(required = false, description = "最终返回条数的上限；不传时默认不超过检索预算的上下文条数") Integer topK,
            @ToolParam(required = false, description = "知识集合 ID，为空表示全库检索") Long collectionId,
            @ToolParam(required = false, description = "相似度阈值（0~1），为空使用默认配置") Double threshold,
            @ToolParam(required = false, description = "逗号分隔的受限文档 ID 白名单") String restrictedDocIds,
            @ToolParam(required = false, description = "每通道粗召回预算，为空使用默认配置") Integer recallBudget,
            @ToolParam(required = false, description = "RRF 融合后送精排的候选上限，为空使用默认配置") Integer candidateLimit,
            @ToolParam(required = false, description = "精排后最终输出条数，为空使用默认配置") Integer contextTopK,
            @ToolParam(required = false, description = "检索意图标识，默认 knowledge；评测场景传 EVAL") String intent) {
        if (query == null || query.isBlank()) {
            Map<String, Object> errorBody = new LinkedHashMap<>();
            errorBody.put("success", false);
            errorBody.put("error", "检索词为空，无法执行知识检索");
            return toJson(errorBody);
        }

        SearchContext searchContext = buildSearchContext(
                query, topK, collectionId, threshold, restrictedDocIds,
                recallBudget, candidateLimit, contextTopK, intent);
        MultiChannelRetrievalEngine.RetrievalResult result = retrievalEngine.retrieve(searchContext);

        List<RetrievedChunk> chunks = result.getFinalChunks();
        if (chunks == null) {
            chunks = List.of();
        }
        List<SearchChannelResult> channelResults = result.getChannelResults();

        // 结构化召回摘要，供调用方轨迹与前端展示
        Map<String, Object> retrievalSummary = new LinkedHashMap<>();
        List<Map<String, Object>> channelList = new ArrayList<>();
        StringBuilder channelLineBuilder = new StringBuilder();
        int totalCandidates = 0;
        if (channelResults != null) {
            for (SearchChannelResult channelResult : channelResults) {
                int hitCount = 0;
                if (channelResult.getChunks() != null) {
                    hitCount = channelResult.getChunks().size();
                }
                totalCandidates += hitCount;

                Map<String, Object> channelItem = new LinkedHashMap<>();
                channelItem.put("name", channelResult.getChannelName());
                channelItem.put("hits", hitCount);
                channelItem.put("latencyMs", channelResult.getLatencyMs());
                channelList.add(channelItem);

                if (!channelLineBuilder.isEmpty()) {
                    channelLineBuilder.append(" / ");
                }
                String channelName = channelResult.getChannelName();
                String channelLabel;
                if ("vector".equals(channelName)) {
                    channelLabel = "向量";
                } else if ("keyword".equals(channelName)) {
                    channelLabel = "关键词";
                } else if ("web-search".equals(channelName)) {
                    channelLabel = "联网";
                } else if (channelName == null) {
                    channelLabel = "未知";
                } else {
                    channelLabel = channelName;
                }
                channelLineBuilder.append(channelLabel).append(' ').append(hitCount).append(" 条");
            }
            retrievalSummary.put("channels", channelList);
        }
        retrievalSummary.put("finalHits", chunks.size());

        String observation;
        List<Map<String, Object>> chunkDocs = new ArrayList<>(chunks.size());
        if (chunks.isEmpty()) {
            // 空召回需区分「通道有候选但被精排下限清零」与「各通道无召回」，便于上层模型与排障判断
            String channelLine;
            if (channelLineBuilder.isEmpty()) {
                channelLine = "无";
            } else {
                channelLine = channelLineBuilder.toString();
            }
            if (totalCandidates > 0) {
                String scoreHint = "";
                if (minRelevanceScore > 0) {
                    scoreHint = "——相关度低于下限 " + minRelevanceScore;
                }
                observation = "未检索到相关资料（各通道召回 " + channelLine + "，共 " + totalCandidates
                        + " 条候选，融合精排后 0 条达标" + scoreHint + "）。";
            } else {
                observation = "未检索到相关资料（各通道均无召回：" + channelLine + "）。";
            }
        } else {
            StringBuilder obsBuilder = new StringBuilder("命中 ").append(chunks.size()).append(" 条：\n");
            int ref = 1;
            for (RetrievedChunk chunk : chunks) {
                Map<String, Object> metadata = chunk.getMetadata();
                if (metadata == null) {
                    metadata = Map.of();
                }

                String heading = null;
                Object rawHeading = metadata.get("heading");
                if (rawHeading != null && !String.valueOf(rawHeading).isBlank()) {
                    heading = String.valueOf(rawHeading);
                } else {
                    Object rawOutline = metadata.get("outline_path");
                    if (rawOutline != null && !String.valueOf(rawOutline).isBlank()) {
                        heading = String.valueOf(rawOutline);
                    }
                }

                String channelName = null;
                if (chunk.getChannelType() != null) {
                    channelName = chunk.getChannelType().name();
                }

                Map<String, Object> doc = new LinkedHashMap<>();
                doc.put("ref", ref);
                doc.put("content", chunk.getContent());
                doc.put("score", chunk.getScore());
                doc.put("originalScore", chunk.getOriginalScore());
                doc.put("channel", channelName);
                doc.put("docName", metadata.get("doc_name"));
                doc.put("heading", heading);
                doc.put("metadata", metadata);
                chunkDocs.add(doc);

                String preview;
                String chunkContent = chunk.getContent();
                if (chunkContent == null) {
                    preview = "";
                } else if (chunkContent.length() <= 160) {
                    preview = chunkContent;
                } else {
                    preview = chunkContent.substring(0, 160) + "…";
                }
                obsBuilder.append("[ref=").append(ref).append("] ").append(preview).append('\n');
                ref++;
            }
            observation = obsBuilder.toString();
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("query", query);
        response.put("observation", observation);
        response.put("chunks", chunkDocs);
        response.put("retrieval", retrievalSummary);
        return toJson(response);
    }

    @Tool(name = "knowledge_assemble_context",
            description = "检索知识库并按文档分组组装带引用编号的 RAG 上下文与来源溯源列表")
    public String knowledgeAssembleContext(
            @ToolParam(description = "检索查询词") String query,
            @ToolParam(required = false, description = "返回条数上限，不传或 <=0 时使用默认配置") Integer topK,
            @ToolParam(required = false, description = "知识集合 ID，为空表示全库检索") Long collectionId) {
        if (query == null || query.isBlank()) {
            Map<String, Object> errorBody = new LinkedHashMap<>();
            errorBody.put("success", false);
            errorBody.put("error", "检索词为空，无法组装知识上下文");
            return toJson(errorBody);
        }

        SearchContext searchContext = buildSearchContext(
                query, topK, collectionId, null, null, null, null, null, null);
        MultiChannelRetrievalEngine.RetrievalResult result = retrievalEngine.retrieve(searchContext);
        List<RetrievedChunk> chunks = result.getFinalChunks();
        if (chunks == null) {
            chunks = List.of();
        }
        RagContextAssembler.RagContext ragContext = ragContextAssembler.buildContextText(chunks);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("query", query);
        response.put("docCount", ragContext.docCount());
        response.put("contextText", ragContext.text());
        response.put("citations", ragContext.citations());
        return toJson(response);
    }

    @Tool(name = "knowledge_list_documents",
            description = "列出知识库当前已入库的文档名称清单")
    public String knowledgeListDocuments() {
        List<String> documents = List.of();
        if (documentCatalogProvider != null) {
            DocumentCatalog catalog = documentCatalogProvider.getIfAvailable();
            if (catalog != null) {
                List<String> names = catalog.allDocumentNames();
                if (names != null) {
                    documents = names;
                }
            }
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("count", documents.size());
        response.put("documents", documents);
        return toJson(response);
    }

    private SearchContext buildSearchContext(String query, Integer topK, Long collectionId,
                                             Double threshold, String restrictedDocIds,
                                             Integer recallBudget, Integer candidateLimit,
                                             Integer contextTopK, String intent) {
        int resolvedTopK;
        if (topK != null && topK > 0) {
            resolvedTopK = topK;
        } else {
            resolvedTopK = chatProperties.getTopK();
        }

        double resolvedThreshold;
        if (threshold != null) {
            resolvedThreshold = threshold;
        } else {
            resolvedThreshold = chatProperties.getSimilarityThreshold();
        }

        int resolvedRecallBudget;
        if (recallBudget != null) {
            resolvedRecallBudget = recallBudget;
        } else {
            resolvedRecallBudget = chatProperties.getRecallBudget();
        }

        int resolvedCandidateLimit;
        if (candidateLimit != null) {
            resolvedCandidateLimit = candidateLimit;
        } else {
            resolvedCandidateLimit = chatProperties.getCandidateLimit();
        }

        int resolvedContextTopK;
        if (contextTopK != null) {
            resolvedContextTopK = contextTopK;
        } else {
            resolvedContextTopK = chatProperties.getContextTopK();
        }

        Set<String> resolvedDocIds = null;
        if (restrictedDocIds != null && !restrictedDocIds.isBlank()) {
            Set<String> parsed = new LinkedHashSet<>();
            for (String item : restrictedDocIds.split(",")) {
                String trimmed = item.trim();
                if (!trimmed.isEmpty()) {
                    parsed.add(trimmed);
                }
            }
            if (!parsed.isEmpty()) {
                resolvedDocIds = parsed;
            }
        }

        String resolvedIntent;
        if (intent != null && !intent.isBlank()) {
            resolvedIntent = intent;
        } else {
            resolvedIntent = "knowledge";
        }

        RetrievalBudget budget = RetrievalBudget.builder()
                .recallBudget(resolvedRecallBudget)
                .candidateLimit(resolvedCandidateLimit)
                .contextTopK(resolvedContextTopK)
                .build();

        return SearchContext.builder()
                .query(query)
                .rewrittenQuery(query)
                .topK(resolvedTopK)
                .threshold(resolvedThreshold)
                .budget(budget)
                .collectionId(collectionId)
                .restrictedDocIds(resolvedDocIds)
                .metadata(Map.of("intent", resolvedIntent))
                .build();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("MCP 工具响应序列化失败: " + e.getMessage(), e);
        }
    }
}
