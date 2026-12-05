package com.jjx.ai.llmobservability.observation.exporter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jjx.ai.llmobservability.backends.langfuse.LangfuseAttributeKeyMapper;
import com.jjx.ai.llmobservability.observation.event.TelemetryEvent;
import com.jjx.ai.llmobservability.observation.event.TelemetryEvent.EventType;
import com.jjx.ai.llmobservability.observation.span.SpanWriter;
import com.jjx.ai.llmobservability.observation.support.AttributeKeys;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * step IO 落 span 的键名与取值回归（2026-12-05）。
 *
 * <p>此前 STEP_INPUT / STEP_OUTPUT 写的是裸 {@code input} / {@code output}。OpenObserve 把带 {@code input}
 * 属性的 span 一律当成 LLM 调用：搬进 {@code gen_ai_input/output_messages}，再补
 * {@code gen_ai.operation.name=span}、token=0、成本 0 这组占位值——业务步骤全被画成模型调用，
 * 一条对话 trace 71 个 span 里 29 个带消息属性、共 1.5 MB。</p>
 *
 * <p>现在改写 {@code {ns}.step.input/output}（紧凑摘要）。本测试锁住：键名不再是裸 input / output、
 * 值是紧凑摘要、流式回答原文照旧整段落（根 span 与入口 span 的回答靠它带过去）、
 * Langfuse 那边仍拿到 observation 输入输出、trace 级 IO 与标签的写法不受影响。</p>
 */
class SpanAttributeExporterTest {

    private final RecordingWriter writer = new RecordingWriter();

    @Test
    void stepInputGoesToNamespacedKeyAsCompactJson() {
        TelemetryEvent event = new TelemetryEvent(EventType.STEP_INPUT, "rag.retrieve", null,
                Map.of("hits", List.of("a", "b", "c", "d")));

        new SpanAttributeExporter(List.of()).export(event, writer);

        assertEquals(Set.of(AttributeKeys.stepInput()), writer.attributes.keySet());
        assertEquals("{\"hits\":[\"a\",\"b\",\"c\"],\"_truncated\":true}", writer.attributes.get(AttributeKeys.stepInput()));
        assertFalse(writer.attributes.containsKey("input"), "裸 input 会让 OpenObserve 把步骤 span 当成 LLM 调用");
    }

    @Test
    void rawStepOutputIsWrittenVerbatim() {
        String answer = "回答原文".repeat(100);
        TelemetryEvent event = new TelemetryEvent(EventType.STEP_OUTPUT, "rag.answer", null, answer);
        event.setRaw(true);

        new SpanAttributeExporter(List.of()).export(event, writer);

        assertEquals(Map.of(AttributeKeys.stepOutput(), answer), writer.attributes);
    }

    @Test
    void objectStepOutputIsCompacted() {
        TelemetryEvent event = new TelemetryEvent(EventType.STEP_OUTPUT, "rag.retrieve", null,
                Map.of("hits", List.of(1, 2, 3, 4)));

        new SpanAttributeExporter(List.of()).export(event, writer);

        assertEquals(Map.of(AttributeKeys.stepOutput(), "{\"hits\":[1,2,3],\"_truncated\":true}"), writer.attributes);
        assertFalse(writer.attributes.containsKey("output"), "裸 output 同样会被 OpenObserve 当成 LLM 输出");
    }

    @Test
    void langfuseMappingAddsObservationInputOutput() {
        TelemetryEvent event = new TelemetryEvent(EventType.STEP_INPUT, "rag.retrieve", null, Map.of("query", "q"));

        new SpanAttributeExporter(List.of(new LangfuseAttributeKeyMapper())).export(event, writer);

        // 原键保留，Langfuse 认的键追加同值
        assertEquals(Set.of(AttributeKeys.stepInput(), "langfuse.observation.input"), writer.attributes.keySet());
        assertEquals(writer.attributes.get(AttributeKeys.stepInput()),
                writer.attributes.get("langfuse.observation.input"));
    }

    @Test
    void traceLevelIoKeepsGenAiKeysAndFullContent() {
        TelemetryEvent question = new TelemetryEvent(EventType.TRACE_IO, "rag.chat", null, Map.of("role", "user"));
        question.setIoKey(AttributeKeys.TRACE_INPUT);
        String answer = "回答原文".repeat(100);
        TelemetryEvent output = new TelemetryEvent(EventType.TRACE_IO, "rag.chat", null, answer);
        output.setIoKey(AttributeKeys.TRACE_OUTPUT);
        SpanAttributeExporter exporter = new SpanAttributeExporter(List.of());

        exporter.export(question, writer);
        exporter.export(output, writer);

        // trace 级输入输出是真正的 GenAI 消息属性，OpenObserve / Langfuse 原生识别：键名与全文都不动
        assertEquals("{\"role\":\"user\"}", writer.attributes.get(AttributeKeys.TRACE_INPUT));
        assertEquals(answer, writer.attributes.get(AttributeKeys.TRACE_OUTPUT));
        assertEquals(Set.of(AttributeKeys.TRACE_INPUT, AttributeKeys.TRACE_OUTPUT), writer.attributes.keySet());
    }

    @Test
    void attributeEventBecomesTag() {
        TelemetryEvent event = new TelemetryEvent(EventType.ATTRIBUTE, "llm", null, "deepseek-chat");
        event.setIoKey(AttributeKeys.GEN_AI_REQUEST_MODEL);

        new SpanAttributeExporter(List.of()).export(event, writer);

        assertEquals(Map.of(AttributeKeys.GEN_AI_REQUEST_MODEL, "deepseek-chat"), writer.tags);
        assertTrue(writer.attributes.isEmpty());
    }

    @Test
    void nullStepDataWritesNothing() {
        TelemetryEvent event = new TelemetryEvent(EventType.STEP_OUTPUT, "rag.retrieve", null, null);

        new SpanAttributeExporter(List.of()).export(event, writer);

        assertTrue(writer.attributes.isEmpty());
    }

    /** 记录 setAttribute / setTag 调用的 SpanWriter。 */
    private static final class RecordingWriter implements SpanWriter {

        private final Map<String, String> attributes = new LinkedHashMap<>();
        private final Map<String, String> tags = new LinkedHashMap<>();

        @Override
        public void setAttribute(String key, String value) {
            attributes.put(key, value);
        }

        @Override
        public void setTag(String key, String value) {
            tags.put(key, value);
        }

        @Override
        public void recordError(Throwable t) {
        }
    }
}
