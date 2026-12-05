package com.jjx.customer.platform.eval.framework;

import com.jjx.customer.platform.knowledge.retrieval.MultiChannelRetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import com.jjx.customer.platform.knowledge.retrieval.RetrievedChunk;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 脚手架默认评测检索执行器：直接调用多通道检索引擎，不依赖业务 Agent 编排。
 * 业务侧实现标注 @Primary 时自动优先，纯脚手架模式作为唯一实现生效。
 */
@Component
@RequiredArgsConstructor
public class DirectKnowledgeEvalExecutor implements EvalRetrievalExecutor {

    private final RetrievalEngine retrievalEngine;

    @Override
    public EvalRetrievalResult execute(String question, SearchContext searchContext, String paradigm, boolean rewrite) {
        MultiChannelRetrievalEngine.RetrievalResult result = retrievalEngine.retrieve(searchContext);
        List<RetrievedChunk> chunks;
        if (result == null || result.getFinalChunks() == null) {
            chunks = List.of();
        } else {
            chunks = result.getFinalChunks();
        }
        return new EvalRetrievalResult(chunks, null, false, null);
    }
}
