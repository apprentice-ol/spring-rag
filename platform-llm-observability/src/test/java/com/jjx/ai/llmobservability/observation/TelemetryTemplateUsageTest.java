package com.jjx.ai.llmobservability.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.jjx.ai.llmobservability.autoconfigure.TelemetryProperties;
import com.jjx.ai.llmobservability.observation.event.TelemetryEvent;
import com.jjx.ai.llmobservability.observation.exporter.ObservationExporter;
import com.jjx.ai.llmobservability.observation.filter.TelemetryFilterChain;
import com.jjx.ai.llmobservability.observation.llm.LlmPricing;
import com.jjx.ai.llmobservability.observation.span.SpanWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * TelemetryTemplate.usage 单测（同 ObservationPipelineFilterTest 的 RecordingExporter 做法）：
 * token 三个键 + cost 三个键的键名与取值 / 未定价模型只记 token 不记 cost。
 */
class TelemetryTemplateUsageTest {

    /** 记录 ATTRIBUTE 事件的 ioKey → 原始值（usage 写的就是 attribute 键，token 是 Integer、成本是文本）。 */
    static final class RecordingExporter implements ObservationExporter {
        final Map<String, Object> seen = new LinkedHashMap<>();

        @Override
        public void export(TelemetryEvent event, SpanWriter target) {
            seen.put(event.getIoKey(), event.getData());
        }
    }

    private TelemetryTemplate template(RecordingExporter exporter) {
        ObservationPipeline pipeline = new ObservationPipeline(
                List.of(), List.of(exporter), new TelemetryFilterChain(List.of()), true);
        // 内置默认价目表里已有 qwen3-rerank（0.4 元/百万输入 token），无需额外配置
        LlmPricing pricing = new LlmPricing(new TelemetryProperties.Pricing());
        return new TelemetryTemplate(null, null, pipeline, "test-tracer", pricing);
    }

    @Test
    void usage写出token与cost六个键_取值正确() {
        RecordingExporter exporter = new RecordingExporter();
        TelemetryTemplate template = template(exporter);

        template.usage("qwen3-rerank", 1000, 0);

        assertEquals(1000, exporter.seen.get("gen_ai.usage.input_tokens"));
        assertEquals(0, exporter.seen.get("gen_ai.usage.output_tokens"));
        assertEquals(1000, exporter.seen.get("gen_ai.usage.total_tokens"));
        // 1000 token × 0.4 元/百万 = 0.0004 元；rerank 只有输入计费（输出单价 0）
        assertEquals("0.000400", exporter.seen.get("gen_ai.usage.cost.input"));
        assertEquals("0.000000", exporter.seen.get("gen_ai.usage.cost.output"));
        assertEquals("0.000400", exporter.seen.get("gen_ai.usage.cost"));
    }

    @Test
    void 未定价模型只写token三个键不写cost() {
        RecordingExporter exporter = new RecordingExporter();
        TelemetryTemplate template = template(exporter);

        template.usage("never-priced-model", 7, 3);

        assertEquals(7, exporter.seen.get("gen_ai.usage.input_tokens"));
        assertEquals(3, exporter.seen.get("gen_ai.usage.output_tokens"));
        assertEquals(10, exporter.seen.get("gen_ai.usage.total_tokens"));
        assertFalse(exporter.seen.containsKey("gen_ai.usage.cost"),
                "单价表里没有的模型只记 token、不记成本（与 LlmCostObservationFilter 口径一致）");
        assertFalse(exporter.seen.containsKey("gen_ai.usage.cost.input"));
        assertFalse(exporter.seen.containsKey("gen_ai.usage.cost.output"));
    }
}
