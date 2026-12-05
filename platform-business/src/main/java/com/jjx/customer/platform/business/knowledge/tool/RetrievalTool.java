package com.jjx.customer.platform.business.knowledge.tool;

import com.agentframework.definition.tool.ToolParameter;
import com.agentframework.definition.tool.ToolSchema;
import com.agentframework.engine.toolexecutor.Tool;
import com.agentframework.engine.toolexecutor.ToolContext;
import com.agentframework.engine.toolexecutor.ToolInput;
import com.agentframework.engine.toolexecutor.ToolResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalBudget;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 知识检索工具（新内核 {@link Tool} 契约）。
 *
 * <p>检索能力通过 Spring AI MCP {@link ToolCallback} 契约调用 {@code platform-knowledge}
 * 暴露的 {@code knowledge_retrieve} 工具，业务层不再直接依赖底层检索引擎实现。</p>
 *
 * <p>命中片段带 {@code [ref=N]} 编号进观测文本（回喂模型），结构化明细（query/chunks/retrieval）
 * 经 {@code ToolResult.data} 流出，与上下游编排/轨迹契约保持完全一致。</p>
 */
public class RetrievalTool implements Tool {

    /** 工具 id（阶段白名单与 ToolNodeDefinition.toolRef 引用）。 */
    public static final String TOOL_ID = "retrieve_knowledge";

    /** 调用方在引擎槽位里预置 SearchContext 的键（编排层经 Input.slots 传入）。 */
    public static final String SEARCH_CONTEXT_SLOT = "search_context";

    /** platform-knowledge MCP 暴露的知识检索工具名。 */
    public static final String MCP_TOOL_NAME = "knowledge_retrieve";

    private static final TypeReference<List<Map<String, Object>>> CHUNKS_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ToolCallback knowledgeRetrieveCallback;
    private final ObjectMapper objectMapper;
    private final int defaultTopK;
    private final double similarityThreshold;
    private final int recallBudget;
    private final int candidateLimit;
    private final int contextTopK;

    public RetrievalTool(ToolCallback knowledgeRetrieveCallback,
                         ObjectMapper objectMapper,
                         int defaultTopK,
                         double similarityThreshold,
                         int recallBudget,
                         int candidateLimit,
                         int contextTopK) {
        this.knowledgeRetrieveCallback = Objects.requireNonNull(
                knowledgeRetrieveCallback, "knowledgeRetrieveCallback 不能为空");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为空");
        this.defaultTopK = defaultTopK;
        this.similarityThreshold = similarityThreshold;
        this.recallBudget = recallBudget;
        this.candidateLimit = candidateLimit;
        this.contextTopK = contextTopK;
    }

    public RetrievalTool(ToolCallbackProvider knowledgeMcpProvider,
                         ObjectMapper objectMapper,
                         int defaultTopK,
                         double similarityThreshold,
                         int recallBudget,
                         int candidateLimit,
                         int contextTopK) {
        this(resolveRetrieveCallback(knowledgeMcpProvider), objectMapper,
                defaultTopK, similarityThreshold, recallBudget, candidateLimit, contextTopK);
    }

    /** 从 Knowledge MCP Provider 中查找 {@value #MCP_TOOL_NAME} 回调。 */
    public static ToolCallback resolveRetrieveCallback(ToolCallbackProvider provider) {
        if (provider == null) {
            throw new IllegalStateException("未找到 knowledgeMcpToolCallbackProvider，无法初始化知识检索工具");
        }
        ToolCallback[] callbacks = provider.getToolCallbacks();
        if (callbacks != null) {
            for (ToolCallback callback : callbacks) {
                if (callback != null && callback.getToolDefinition() != null
                        && MCP_TOOL_NAME.equals(callback.getToolDefinition().name())) {
                    return callback;
                }
            }
        }
        throw new IllegalStateException("MCP Provider 中未注册必需工具: " + MCP_TOOL_NAME);
    }

    @Override
    public String id() {
        return TOOL_ID;
    }

    @Override
    public ToolSchema schema() {
        return ToolSchema.of(TOOL_ID, "在知识库中检索操作手册、接口文档、报文样例等资料，"
                        + "命中结果带 [ref=N] 编号供后续引用",
                ToolParameter.required("query", "string"),
                ToolParameter.of("topN", "number", defaultTopK));
    }

    @Override
    public ToolResult invoke(ToolInput input, ToolContext context) {
        String query = input.string("query", "");
        if (query == null || query.isBlank()) {
            return ToolResult.failed("检索词为空，无法执行知识检索");
        }
        int topN = input.integer("topN", defaultTopK);

        // 优先透传编排层经 Input.slots 预置的 SearchContext（集合/白名单/预算/意图），缺省使用配置默认值
        SearchContext origin = null;
        if (context != null && context.slots() != null) {
            Object attr = context.slots().get(SEARCH_CONTEXT_SLOT);
            if (attr instanceof SearchContext ctx) {
                origin = ctx;
            }
        }

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("query", query);
        args.put("topK", topN);
        if (origin != null) {
            if (origin.getCollectionId() != null) {
                args.put("collectionId", origin.getCollectionId());
            }
            args.put("threshold", origin.getThreshold());
            if (origin.getRestrictedDocIds() != null && !origin.getRestrictedDocIds().isEmpty()) {
                args.put("restrictedDocIds", String.join(",", origin.getRestrictedDocIds()));
            }
            RetrievalBudget budget = origin.getBudget();
            if (budget != null) {
                args.put("recallBudget", budget.getRecallBudget());
                args.put("candidateLimit", budget.getCandidateLimit());
                args.put("contextTopK", budget.getContextTopK());
            } else {
                args.put("recallBudget", recallBudget);
                args.put("candidateLimit", candidateLimit);
                args.put("contextTopK", contextTopK);
            }
            String intent = "knowledge";
            if (origin.getMetadata() != null && origin.getMetadata().get("intent") != null) {
                String rawIntent = String.valueOf(origin.getMetadata().get("intent"));
                if (!rawIntent.isBlank()) {
                    intent = rawIntent;
                }
            }
            args.put("intent", intent);
        } else {
            args.put("threshold", similarityThreshold);
            args.put("recallBudget", recallBudget);
            args.put("candidateLimit", candidateLimit);
            args.put("contextTopK", contextTopK);
            args.put("intent", "knowledge");
        }

        String rawResponse;
        try {
            String argsJson = objectMapper.writeValueAsString(args);
            rawResponse = knowledgeRetrieveCallback.call(argsJson);
        } catch (Exception e) {
            return ToolResult.failed("知识检索 MCP 调用失败: " + e.getMessage());
        }

        JsonNode root;
        try {
            if (rawResponse == null || rawResponse.isBlank()) {
                return ToolResult.failed("知识检索 MCP 返回空响应");
            }
            root = objectMapper.readTree(rawResponse);
        } catch (Exception e) {
            return ToolResult.failed("知识检索 MCP 响应解析失败: " + e.getMessage());
        }

        if (!root.path("success").asBoolean(false)) {
            String error = root.path("error").asText("知识检索失败");
            return ToolResult.failed(error);
        }

        String observation = root.path("observation").asText("");
        List<Map<String, Object>> chunks = List.of();
        JsonNode chunksNode = root.get("chunks");
        if (chunksNode != null && chunksNode.isArray()) {
            chunks = objectMapper.convertValue(chunksNode, CHUNKS_TYPE);
        }

        Map<String, Object> retrieval = Map.of();
        JsonNode retrievalNode = root.get("retrieval");
        if (retrievalNode != null && retrievalNode.isObject()) {
            retrieval = objectMapper.convertValue(retrievalNode, MAP_TYPE);
        }

        return ToolResult.ok(observation, Map.of(
                "query", query,
                "chunks", chunks,
                "retrieval", retrieval));
    }
}
