package com.jjx.customer.platform.business.eval;

import com.jjx.customer.platform.business.knowledge.KnowledgeRunner;
import com.jjx.customer.platform.business.knowledge.RewritePolicy;
import com.jjx.customer.platform.eval.framework.EvalRetrievalExecutor;
import com.jjx.customer.platform.eval.framework.EvalRetrievalResult;
import com.jjx.customer.platform.knowledge.retrieval.SearchContext;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 业务评测检索执行器：将评测检索委托给 {@link KnowledgeRunner} 按范式与改写策略执行。
 */
@Primary
@Component
@RequiredArgsConstructor
public class BusinessEvalRetrievalExecutor implements EvalRetrievalExecutor {

    private final KnowledgeRunner knowledgeRunner;

    @Override
    public EvalRetrievalResult execute(String question, SearchContext searchContext, String paradigm, boolean rewrite) {
        RewritePolicy rewritePolicy;
        if (rewrite) {
            rewritePolicy = RewritePolicy.FORCE;
        } else {
            rewritePolicy = RewritePolicy.OFF;
        }
        KnowledgeRunner.KnowledgeAnswer answer = knowledgeRunner.retrieve(
                question, searchContext, paradigm, KnowledgeRunner.RunContext.forEval(rewritePolicy));
        return new EvalRetrievalResult(
                answer.chunks(), answer.trace(), answer.isRoutedElsewhere(), answer.routeTarget());
    }
}
