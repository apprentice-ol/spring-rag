package com.jjx.customer.platform.business.knowledge.tool;

import com.agentframework.engine.toolexecutor.ToolContext;
import com.agentframework.engine.toolexecutor.ToolInput;
import com.agentframework.engine.toolexecutor.ToolResult;
import com.agentframework.runtime.slot.Slots;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.config.properties.ChatProperties;
import com.jjx.customer.platform.document.DocumentCatalog;
import com.jjx.customer.platform.knowledge.mcp.KnowledgeMcpTools;
import com.jjx.customer.platform.knowledge.rag.RagContextAssembler;
import com.jjx.customer.platform.knowledge.retrieval.MultiChannelRetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalBudget;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievedChunk;
import com.jjx.customer.platform.knowledge.retrieval.SearchChannelResult;
import com.jjx.customer.platform.knowledge.retrieval.SearchChannelType;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端验证 {@code RetrievalTool -> MCP ToolCallback -> KnowledgeMcpTools -> RetrievalEngine} 整条链路：
 * 空召回归因、命中结构化数据与 {@link SearchContext} 槽位透传。
 */
class RetrievalToolTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static RetrievalTool toolBackedByMcp(RetrievalEngine engine, double minRelevanceScore) {
        ChatProperties props = new ChatProperties();
        props.setTopK(10);
        props.setSimilarityThreshold(0.0);
        props.setRecallBudget(20);
        props.setCandidateLimit(40);
        props.setContextTopK(10);

        KnowledgeMcpTools mcpTools = new KnowledgeMcpTools(
                engine,
                new RagContextAssembler(null),
                props,
                new StaticListableBeanFactory().getBeanProvider(DocumentCatalog.class),
                MAPPER,
                minRelevanceScore);
        ToolCallbackProvider provider = MethodToolCallbackProvider.builder()
                .toolObjects(mcpTools)
                .build();
        return new RetrievalTool(provider, MAPPER, 10, 0.0, 20, 40, 10);
    }

    private static SearchChannelResult channel(String name, int hits) {
        SearchChannelType type;
        if (hits > 0 && "keyword".equals(name)) {
            type = SearchChannelType.KEYWORD;
        } else {
            type = SearchChannelType.VECTOR;
        }
        return SearchChannelResult.builder()
                .channelType(type)
                .channelName(name)
                .chunks(Collections.nCopies(hits, null))
                .latencyMs(1)
                .build();
    }

    @Test
    void 空召回且有通道候选时_经MCP契约观测文本须归因到精排下限() {
        RetrievalEngine engine = context -> new MultiChannelRetrievalEngine.RetrievalResult(
                List.of(channel("vector", 20), channel("keyword", 18)), List.of(), 1);
        RetrievalTool tool = toolBackedByMcp(engine, 0.3);

        ToolResult result = tool.invoke(
                ToolInput.of(Map.of("query", "fire triangle")), ToolContext.of("s1", "n1"));

        assertTrue(result.success());
        assertTrue(result.output().contains("向量 20 条"), "实际=" + result.output());
        assertTrue(result.output().contains("关键词 18 条"), "实际=" + result.output());
        assertTrue(result.output().contains("共 38 条候选"), "实际=" + result.output());
        assertTrue(result.output().contains("0 条达标"), "实际=" + result.output());
        assertTrue(result.output().contains("下限 0.3"), "实际=" + result.output());
    }

    @Test
    void 通道本身就无召回时_经MCP契约不提精排下限() {
        RetrievalEngine engine = context -> new MultiChannelRetrievalEngine.RetrievalResult(
                List.of(channel("vector", 0), channel("keyword", 0)), List.of(), 1);
        RetrievalTool tool = toolBackedByMcp(engine, 0.3);

        ToolResult result = tool.invoke(
                ToolInput.of(Map.of("query", "fire triangle")), ToolContext.of("s1", "n1"));

        assertTrue(result.success());
        assertTrue(result.output().contains("均无召回"), "实际=" + result.output());
        assertFalse(result.output().contains("达标"), "通道零召回时不应归因到精排。实际=" + result.output());
    }

    @Test
    @SuppressWarnings("unchecked")
    void 命中与SearchContext槽位透传_经MCP契约还原完整结构化数据() {
        AtomicReference<SearchContext> captured = new AtomicReference<>();
        RetrievedChunk chunk = new RetrievedChunk(
                "订单超时自动取消规则说明", 0.91,
                Map.of("doc_id", "doc-9", "doc_name", "订单规则.md", "outline_path", "超时处理"),
                SearchChannelType.VECTOR);
        chunk.setOriginalScore(0.82);

        RetrievalEngine engine = context -> {
            captured.set(context);
            return new MultiChannelRetrievalEngine.RetrievalResult(
                    List.of(channel("vector", 4)), List.of(chunk), 5);
        };
        RetrievalTool tool = toolBackedByMcp(engine, 0.3);

        SearchContext origin = SearchContext.builder()
                .collectionId(99L)
                .threshold(0.2)
                .restrictedDocIds(Set.of("doc-9"))
                .budget(RetrievalBudget.builder().recallBudget(50).candidateLimit(30).contextTopK(8).build())
                .metadata(Map.of("intent", "EVAL"))
                .build();
        ToolContext toolContext = ToolContext.of("s2", "n2")
                .withSlots(new Slots(Map.of(RetrievalTool.SEARCH_CONTEXT_SLOT, origin)));

        ToolResult result = tool.invoke(ToolInput.of(Map.of("query", "订单超时取消", "topN", 6)), toolContext);

        assertTrue(result.success());
        assertTrue(result.output().contains("[ref=1] 订单超时自动取消规则说明"));
        assertEquals("订单超时取消", result.data().get("query"));
        List<Map<String, Object>> chunks = (List<Map<String, Object>>) result.data().get("chunks");
        assertEquals(1, chunks.size());
        assertEquals("订单规则.md", chunks.get(0).get("docName"));
        assertEquals("超时处理", chunks.get(0).get("heading"));

        SearchContext actual = captured.get();
        assertEquals(6, actual.getTopK());
        assertEquals(99L, actual.getCollectionId());
        assertEquals(0.2, actual.getThreshold(), 1e-6);
        assertEquals(Set.of("doc-9"), actual.getRestrictedDocIds());
        assertEquals(50, actual.getBudget().getRecallBudget());
        assertEquals(30, actual.getBudget().getCandidateLimit());
        assertEquals(8, actual.getBudget().getContextTopK());
        assertEquals("EVAL", actual.getMetadata().get("intent"));
    }
}
