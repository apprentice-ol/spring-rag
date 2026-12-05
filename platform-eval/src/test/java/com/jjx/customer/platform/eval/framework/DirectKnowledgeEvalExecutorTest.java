package com.jjx.customer.platform.eval.framework;

import com.jjx.customer.platform.knowledge.retrieval.MultiChannelRetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievedChunk;
import com.jjx.customer.platform.knowledge.retrieval.SearchChannelType;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DirectKnowledgeEvalExecutor} 单测：验证纯脚手架直连检索引擎的正常返回与空结果兜底。
 */
class DirectKnowledgeEvalExecutorTest {

    @Test
    void 正常检索_透传上下文并返回最终分片() {
        RetrievedChunk chunk = new RetrievedChunk("报销流程说明", 0.92, Map.of("doc_id", "d1"), SearchChannelType.VECTOR);
        AtomicReference<SearchContext> captured = new AtomicReference<>();
        RetrievalEngine engine = ctx -> {
            captured.set(ctx);
            return new MultiChannelRetrievalEngine.RetrievalResult(List.of(), List.of(chunk), 12L);
        };

        DirectKnowledgeEvalExecutor executor = new DirectKnowledgeEvalExecutor(engine);
        SearchContext searchContext = SearchContext.builder().query("报销怎么走").topK(5).build();

        EvalRetrievalResult result = executor.execute("报销怎么走", searchContext, "knowledge", false);

        assertSame(searchContext, captured.get());
        assertEquals(1, result.chunks().size());
        assertEquals("报销流程说明", result.chunks().get(0).getContent());
        assertNull(result.agentTrace());
        assertFalse(result.routedElsewhere());
        assertNull(result.routeTarget());
    }

    @Test
    void 检索结果或分片为null_返回空列表() {
        DirectKnowledgeEvalExecutor nullResultExecutor = new DirectKnowledgeEvalExecutor(ctx -> null);
        SearchContext searchContext = SearchContext.builder().query("空结果").topK(5).build();

        EvalRetrievalResult nullResult = nullResultExecutor.execute("空结果", searchContext, "knowledge", true);
        assertTrue(nullResult.chunks().isEmpty());
        assertNull(nullResult.agentTrace());
        assertFalse(nullResult.routedElsewhere());
        assertNull(nullResult.routeTarget());

        DirectKnowledgeEvalExecutor nullChunksExecutor = new DirectKnowledgeEvalExecutor(
                ctx -> new MultiChannelRetrievalEngine.RetrievalResult(List.of(), null, 1L));
        EvalRetrievalResult nullChunks = nullChunksExecutor.execute("空分片", searchContext, "knowledge", false);
        assertTrue(nullChunks.chunks().isEmpty());
    }
}
