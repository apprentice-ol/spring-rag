package com.jjx.customer.platform.knowledge.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.config.properties.ChatProperties;
import com.jjx.customer.platform.document.DocumentCatalog;
import com.jjx.customer.platform.knowledge.rag.RagContextAssembler;
import com.jjx.customer.platform.knowledge.retrieval.MultiChannelRetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievedChunk;
import com.jjx.customer.platform.knowledge.retrieval.SearchChannelResult;
import com.jjx.customer.platform.knowledge.retrieval.SearchChannelType;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeMcpToolsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ChatProperties defaultChatProperties() {
        ChatProperties props = new ChatProperties();
        props.setTopK(10);
        props.setSimilarityThreshold(0.0);
        props.setRecallBudget(60);
        props.setCandidateLimit(40);
        props.setContextTopK(10);
        return props;
    }

    private static ObjectProvider<DocumentCatalog> catalogProvider(DocumentCatalog catalog) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        if (catalog != null) {
            factory.addBean("documentCatalog", catalog);
        }
        return factory.getBeanProvider(DocumentCatalog.class);
    }

    private static SearchChannelResult channel(String name, int hits, long latencyMs) {
        SearchChannelType type;
        if ("keyword".equals(name)) {
            type = SearchChannelType.KEYWORD;
        } else {
            type = SearchChannelType.VECTOR;
        }
        return SearchChannelResult.builder()
                .channelType(type)
                .channelName(name)
                .chunks(Collections.nCopies(hits, null))
                .latencyMs(latencyMs)
                .build();
    }

    @Test
    void knowledgeRetrieve_命中时返回结构化片段与上下文参数透传() throws Exception {
        AtomicReference<SearchContext> captured = new AtomicReference<>();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("doc_id", "doc-1");
        meta.put("doc_name", "发票冲红手册.md");
        meta.put("outline_path", "冲红流程 > 专票");
        RetrievedChunk chunk = new RetrievedChunk("专票冲红需先开具红字信息表", 0.88, meta, SearchChannelType.VECTOR);
        chunk.setOriginalScore(0.76);

        RetrievalEngine engine = ctx -> {
            captured.set(ctx);
            return new MultiChannelRetrievalEngine.RetrievalResult(
                    List.of(channel("vector", 5, 12), channel("keyword", 3, 4)),
                    List.of(chunk),
                    16);
        };

        KnowledgeMcpTools tools = new KnowledgeMcpTools(
                engine,
                new RagContextAssembler(null),
                defaultChatProperties(),
                catalogProvider(null),
                MAPPER,
                0.3);

        String json = tools.knowledgeRetrieve(
                "专票如何冲红", 5, 42L, 0.25, "doc-1, doc-2", 30, 20, 6, "EVAL");
        JsonNode root = MAPPER.readTree(json);

        assertTrue(root.path("success").asBoolean());
        assertEquals("专票如何冲红", root.path("query").asText());
        assertTrue(root.path("observation").asText().contains("命中 1 条"));
        assertTrue(root.path("observation").asText().contains("[ref=1] 专票冲红需先开具红字信息表"));
        assertEquals(1, root.path("chunks").size());
        JsonNode first = root.path("chunks").get(0);
        assertEquals(1, first.path("ref").asInt());
        assertEquals("发票冲红手册.md", first.path("docName").asText());
        assertEquals("冲红流程 > 专票", first.path("heading").asText());
        assertEquals("VECTOR", first.path("channel").asText());
        assertEquals(0.88, first.path("score").asDouble(), 1e-6);
        assertEquals(0.76, first.path("originalScore").asDouble(), 1e-6);
        assertEquals(1, root.path("retrieval").path("finalHits").asInt());
        assertEquals(2, root.path("retrieval").path("channels").size());

        SearchContext ctx = captured.get();
        assertEquals(5, ctx.getTopK());
        assertEquals(42L, ctx.getCollectionId());
        assertEquals(0.25, ctx.getThreshold(), 1e-6);
        assertEquals(Set.of("doc-1", "doc-2"), ctx.getRestrictedDocIds());
        assertEquals(30, ctx.getBudget().getRecallBudget());
        assertEquals(20, ctx.getBudget().getCandidateLimit());
        assertEquals(6, ctx.getBudget().getContextTopK());
        assertEquals("EVAL", ctx.getMetadata().get("intent"));
    }

    @Test
    void knowledgeRetrieve_空查询与两类空召回归因() throws Exception {
        RetrievalEngine filteredEngine = ctx -> new MultiChannelRetrievalEngine.RetrievalResult(
                List.of(channel("vector", 20, 10), channel("keyword", 18, 5)),
                List.of(),
                15);
        KnowledgeMcpTools filteredTools = new KnowledgeMcpTools(
                filteredEngine, new RagContextAssembler(null), defaultChatProperties(),
                catalogProvider(null), MAPPER, 0.3);

        JsonNode emptyQuery = MAPPER.readTree(filteredTools.knowledgeRetrieve(
                "  ", null, null, null, null, null, null, null, null));
        assertFalse(emptyQuery.path("success").asBoolean());
        assertTrue(emptyQuery.path("error").asText().contains("检索词为空"));

        JsonNode filtered = MAPPER.readTree(filteredTools.knowledgeRetrieve(
                "fire triangle", null, null, null, null, null, null, null, null));
        assertTrue(filtered.path("success").asBoolean());
        String filteredObs = filtered.path("observation").asText();
        assertTrue(filteredObs.contains("向量 20 条"));
        assertTrue(filteredObs.contains("关键词 18 条"));
        assertTrue(filteredObs.contains("共 38 条候选"));
        assertTrue(filteredObs.contains("0 条达标"));
        assertTrue(filteredObs.contains("下限 0.3"));

        RetrievalEngine zeroEngine = ctx -> new MultiChannelRetrievalEngine.RetrievalResult(
                List.of(channel("vector", 0, 5), channel("keyword", 0, 3)),
                List.of(),
                8);
        KnowledgeMcpTools zeroTools = new KnowledgeMcpTools(
                zeroEngine, new RagContextAssembler(null), defaultChatProperties(),
                catalogProvider(null), MAPPER, 0.3);

        JsonNode zero = MAPPER.readTree(zeroTools.knowledgeRetrieve(
                "fire triangle", null, null, null, null, null, null, null, null));
        String zeroObs = zero.path("observation").asText();
        assertTrue(zeroObs.contains("均无召回"));
        assertFalse(zeroObs.contains("达标"));
    }

    @Test
    void knowledgeAssembleContext_按文档分组组装上下文与引用溯源() throws Exception {
        DocumentCatalog catalog = new DocumentCatalog() {
            @Override
            public List<String> allDocumentNames() {
                return List.of("接口规范.md");
            }

            @Override
            public Map<String, String> sourceLocations(List<String> docIds) {
                return Map.of("doc-1", "https://docs.local/api.md");
            }
        };
        RetrievedChunk c1 = new RetrievedChunk("第一段内容", 0.9,
                Map.of("doc_id", "doc-1", "doc_name", "接口规范.md", "chunk_index", 1),
                SearchChannelType.VECTOR);
        RetrievedChunk c2 = new RetrievedChunk("第二段内容", 0.85,
                Map.of("doc_id", "doc-1", "doc_name", "接口规范.md", "chunk_index", 2),
                SearchChannelType.KEYWORD);
        RetrievalEngine engine = ctx -> new MultiChannelRetrievalEngine.RetrievalResult(
                List.of(channel("vector", 2, 4)), List.of(c2, c1), 4);

        KnowledgeMcpTools tools = new KnowledgeMcpTools(
                engine,
                new RagContextAssembler(catalog),
                defaultChatProperties(),
                catalogProvider(catalog),
                MAPPER,
                0.3);

        JsonNode root = MAPPER.readTree(tools.knowledgeAssembleContext("接口认证方式", 5, 7L));

        assertTrue(root.path("success").asBoolean());
        assertEquals(1, root.path("docCount").asInt());
        assertTrue(root.path("contextText").asText().contains("<content ref=\"1\">"));
        assertTrue(root.path("contextText").asText().indexOf("第一段内容")
                < root.path("contextText").asText().indexOf("第二段内容"));
        assertEquals(1, root.path("citations").size());
        assertEquals("https://docs.local/api.md", root.path("citations").get(0).path("sourceLocation").asText());
    }

    @Test
    void knowledgeListDocuments_有目录返回清单无目录返回空且可注册为三个MCP回调() throws Exception {
        DocumentCatalog catalog = new DocumentCatalog() {
            @Override
            public List<String> allDocumentNames() {
                return List.of("文档A.pdf", "文档B.md");
            }

            @Override
            public Map<String, String> sourceLocations(List<String> docIds) {
                return Map.of();
            }
        };
        RetrievalEngine noopEngine = ctx -> new MultiChannelRetrievalEngine.RetrievalResult(
                List.of(), List.of(), 1);

        KnowledgeMcpTools withCatalog = new KnowledgeMcpTools(
                noopEngine, new RagContextAssembler(catalog), defaultChatProperties(),
                catalogProvider(catalog), MAPPER, 0.0);
        JsonNode listed = MAPPER.readTree(withCatalog.knowledgeListDocuments());
        assertEquals(2, listed.path("count").asInt());
        assertEquals("文档A.pdf", listed.path("documents").get(0).asText());

        KnowledgeMcpTools withoutCatalog = new KnowledgeMcpTools(
                noopEngine, new RagContextAssembler(null), defaultChatProperties(),
                catalogProvider(null), MAPPER, 0.0);
        JsonNode empty = MAPPER.readTree(withoutCatalog.knowledgeListDocuments());
        assertEquals(0, empty.path("count").asInt());
        assertEquals(0, empty.path("documents").size());

        ToolCallbackProvider provider = MethodToolCallbackProvider.builder()
                .toolObjects(withCatalog)
                .build();
        ToolCallback[] callbacks = provider.getToolCallbacks();
        assertEquals(3, callbacks.length);
    }
}
