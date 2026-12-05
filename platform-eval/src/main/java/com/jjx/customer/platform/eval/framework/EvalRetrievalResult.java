package com.jjx.customer.platform.eval.framework;

import com.jjx.customer.platform.knowledge.retrieval.RetrievedChunk;
import java.util.List;

/**
 * 评测检索执行结果：由 {@link EvalRetrievalExecutor} 返回给 {@code EvalRunner} 消费。
 */
public record EvalRetrievalResult(List<RetrievedChunk> chunks, Object agentTrace, boolean routedElsewhere, String routeTarget) {
}
