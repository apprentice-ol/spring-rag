package com.jjx.customer.platform.eval.framework;

import com.jjx.customer.platform.knowledge.retrieval.SearchContext;

/**
 * 评测检索执行 SPI：解耦评测引擎与具体检索编排实现。
 *
 * <p>纯脚手架模式默认由 {@link DirectKnowledgeEvalExecutor} 直接调用多通道检索引擎；
 * 接入业务模块时可提供自定义实现（例如走 Agent 工作流）。</p>
 */
public interface EvalRetrievalExecutor {

    EvalRetrievalResult execute(String question, SearchContext searchContext, String paradigm, boolean rewrite);
}
