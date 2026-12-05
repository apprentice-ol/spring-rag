package com.jjx.ai.llmobservability.observation.exporter;

import com.jjx.ai.llmobservability.observation.support.AttributeKeys;
import com.jjx.ai.llmobservability.observation.support.ObservationJson;
import com.jjx.ai.llmobservability.observation.support.Summarizer;
import com.jjx.ai.llmobservability.observation.span.SpanWriter;
import com.jjx.ai.llmobservability.observation.event.TelemetryEvent;
import java.util.List;
import org.springframework.core.annotation.Order;

/**
 * 写 span attribute 的 exporter（发·出口 A）。
 *
 * <p><b>所属维度</b>：发（{@link ObservationExporter} 内置实现，@Order(10)）。</p>
 *
 * <p><b>职责</b>：把事件写为 span attribute（data 已被 processor 摘要/截断，直接落）：
 * <ul>
 *   <li>STEP_INPUT / STEP_OUTPUT → {@code {ns}.step.input} / {@code {ns}.step.output}（紧凑摘要，见
 *       {@link Summarizer#toCompactJson}）。不用裸 {@code input}/{@code output}：OpenObserve 会把带这两个键的
 *       span 当成 LLM 调用，搬进 gen_ai 消息列并补 token=0 等占位值。</li>
 *   <li>TRACE_IO → {@code event.ioKey}（gen_ai.input/output.messages，OTel GenAI 标准；只在 trace 根与入口 span 上）。</li>
 *   <li>ATTRIBUTE → {@code target.setTag}（低基数标签，可聚合）。</li>
 * </ul>
 * 命中 {@link SpanAttributeKeyMapper} 映射时<b>追加</b>写后端专属 key
 * （原 key 保留）——应用写通用 key，后端（如 Langfuse）自动获得自己认识的字段，与 collector 无关。</p>
 *
 * <p><b>不做什么</b>：不再加工 data（processor 已做；step IO 只做紧凑化）；CUSTOM 不写 attribute（StructuredLogExporter 发日志）。</p>
 */
@Order(10)
public class SpanAttributeExporter implements ObservationExporter {

    private final List<SpanAttributeKeyMapper> keyMappers;

    public SpanAttributeExporter(List<SpanAttributeKeyMapper> keyMappers) {
        this.keyMappers = keyMappers == null ? List.of() : keyMappers;
    }

    @Override
    public void export(TelemetryEvent event, SpanWriter target) {
        switch (event.getType()) {
            case STEP_INPUT -> {
                if (event.getData() != null) {
                    String value = Summarizer.toCompactJson(event.getData());
                    target.setAttribute(AttributeKeys.stepInput(), value);
                    writeMapped(target, AttributeKeys.stepInput(), value);
                }
            }
            case STEP_OUTPUT -> {
                if (event.getData() != null) {
                    String value = stepOutputValue(event);
                    target.setAttribute(AttributeKeys.stepOutput(), value);
                    writeMapped(target, AttributeKeys.stepOutput(), value);
                }
            }
            case TRACE_IO -> {
                if (event.getData() != null) {
                    String value = AttributeKeys.TRACE_INPUT.equals(event.getIoKey())
                            ? stringifyInput(event.getData())
                            : stringifyOutput(event.getData());
                    target.setAttribute(event.getIoKey(), value);
                    writeMapped(target, event.getIoKey(), value);
                }
            }
            case ATTRIBUTE -> {
                String value = event.getData() == null ? "" : event.getData().toString();
                target.setTag(event.getIoKey(), value);
                writeMapped(target, event.getIoKey(), value);
            }
            default -> { /* CUSTOM：不写 attribute */ }
        }
    }

    /** key 命中映射时追加写后端专属 key（原 key 已由调用方写入）。 */
    private void writeMapped(SpanWriter target, String key, String value) {
        for (SpanAttributeKeyMapper mapper : keyMappers) {
            String mapped = mapper.map(key);
            if (mapped != null) {
                target.setAttribute(mapped, value);
            }
        }
    }

    /**
     * 步骤输出落 span 的值。流式回答原文（{@code outputRaw}， rag.answer 的 captureOutput）不收成紧凑摘要：
     * GenAiAttributePropagationSpanProcessor 要从 rag.answer span 上读走整段回答、补到根 span 与入口 span。
     * 它在 SpanIoLimitProcessor 里已经按 maxSpanIo 截过，这里原样落。其余输出一律紧凑摘要。
     */
    private String stepOutputValue(TelemetryEvent event) {
        if (event.isRaw() && event.getData() instanceof CharSequence text) {
            return text.toString();
        }
        return Summarizer.toCompactJson(event.getData());
    }

    /** 输入字段统一 JSON 序列化；序列化失败时降级 toString，保证观测不阻断业务。 */
    private String stringifyInput(Object data) {
        try {
            return ObservationJson.toJson(data);
        } catch (Exception e) {
            return String.valueOf(data);
        }
    }

    /** 输出字段保留字符串原文，其他对象 JSON 序列化。 */
    private String stringifyOutput(Object data) {
        if (data instanceof CharSequence cs) {
            return cs.toString();
        }
        try {
            return ObservationJson.toJson(data);
        } catch (Exception e) {
            return String.valueOf(data);
        }
    }
}
