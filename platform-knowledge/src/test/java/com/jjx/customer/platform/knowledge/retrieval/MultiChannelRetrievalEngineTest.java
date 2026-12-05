package com.jjx.customer.platform.knowledge.retrieval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jjx.customer.platform.config.properties.ChatProperties;
import io.micrometer.observation.ObservationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 多通道检索引擎 topK 硬上限单测：入口收口 budget.contextTopK / 出口截断兜住后处理溢出 /
 * topK 未限定时按 contextTopK / 无 budget 时按 topK。
 */
class MultiChannelRetrievalEngineTest {

    /** 固定返回 count 条的假通道：分数递减，条数即断言目标。 */
    static class FixedChannel implements SearchChannel {
        final int count;

        FixedChannel(int count) {
            this.count = count;
        }

        @Override
        public String getName() {
            return "vector";
        }

        @Override
        public SearchChannelType getType() {
            return SearchChannelType.VECTOR;
        }

        @Override
        public boolean isEnabled(SearchContext context) {
            return true;
        }

        @Override
        public SearchChannelResult search(SearchContext context) {
            List<RetrievedChunk> chunks = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                RetrievedChunk c = new RetrievedChunk("块-" + i, 0.90 - i * 0.01,
                        Map.of("doc_id", "d-" + i), SearchChannelType.VECTOR);
                c.setOriginalScore(0.95 - i * 0.01);
                chunks.add(c);
            }
            return SearchChannelResult.builder().channelType(getType())
                    .channelName(getName()).chunks(chunks).latencyMs(1).build();
        }
    }

    /** 无追踪装配的空 provider：通道名册路径走静默跳过分支（同 CachingRetrievalEngineTest）。 */
    private static ObjectProvider<ObservationRegistry> noRegistry() {
        return new ObjectProvider<>() {
            @Override
            public ObservationRegistry getObject() {
                throw new NoSuchBeanDefinitionException("no registry in test");
            }
        };
    }

    private MultiChannelRetrievalEngine engine(SearchChannel channel) {
        return new MultiChannelRetrievalEngine(List.of(channel), List.of(),
                new ChatProperties(), Runnable::run, noRegistry());
    }

    @Test
    void topK小于contextTopK时收口预算并截断最终结果() {
        MultiChannelRetrievalEngine engine = engine(new FixedChannel(10));
        RetrievalBudget budget = RetrievalBudget.builder().contextTopK(10).build();
        SearchContext ctx = SearchContext.builder().query("发票冲红").topK(3)
                .threshold(0.0).budget(budget).build();

        MultiChannelRetrievalEngine.RetrievalResult result = engine.retrieve(ctx);

        assertEquals(3, budget.getContextTopK(), "入口收口：contextTopK 只会被 topK 压小，精排超采按收口后的数走");
        assertTrue(result.getFinalChunks().size() <= 3, "最终返回不得超过 topK（回归：topK=3 曾返回 19 条）");
    }

    @Test
    void topK未限定时按contextTopK截断() {
        MultiChannelRetrievalEngine engine = engine(new FixedChannel(20));
        RetrievalBudget budget = RetrievalBudget.builder().contextTopK(5).build();
        SearchContext ctx = SearchContext.builder().query("发票冲红").topK(0)
                .threshold(0.0).budget(budget).build();

        MultiChannelRetrievalEngine.RetrievalResult result = engine.retrieve(ctx);

        assertEquals(5, result.getFinalChunks().size(), "topK 不限（<=0）时最终条数仍受 contextTopK 约束");
        assertEquals(5, budget.getContextTopK(), "topK 不限时不得放大 contextTopK");
    }

    @Test
    void 无budget时按topK截断() {
        MultiChannelRetrievalEngine engine = engine(new FixedChannel(10));
        SearchContext ctx = SearchContext.builder().query("发票冲红").topK(2).threshold(0.0).build();

        MultiChannelRetrievalEngine.RetrievalResult result = engine.retrieve(ctx);

        assertEquals(2, result.getFinalChunks().size());
    }
}
