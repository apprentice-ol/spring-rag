package com.jjx.ai.llmobservability.observation.support;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间类型摘要回归：JDK 17+ 模块系统下，默认 Gson 反射访问 {@code java.time.Instant#seconds}
 * 等内部字段会被拒绝，摘要层只能把整个对象降级成 {@code {type,error}} 占位——业务对象带一个
 * 时间字段，整个输入输出就变空白（2026-10-11 真实 trace 上 node:、workflow:、tool: 三类 span 全中招）。
 *
 * <p>修复后（{@link ObservationJson} 注册 java.time 序列化器）时间字段以 ISO-8601 文本保留。
 * 本测试锁住该行为：再有人把摘要层换回裸 Gson / 删掉注册，这里立刻红。</p>
 */
class SummarizerTest {

    record SlotsLike(String question, Instant updatedAt) {
    }

    record ToolResultLike(String tool, Duration latency, Map<String, Object> data) {
    }

    @Test
    void instantFieldIsSerializedAsIsoText() {
        Object summarized = Summarizer.summarize(
                new SlotsLike("token是什么", Instant.parse("2026-10-11T01:00:00Z")));

        String json = ObservationJson.toJson(summarized);
        assertTrue(json.contains("token是什么"), "业务字段必须保留: " + json);
        assertTrue(json.contains("2026-10-11T01:00:00Z"), "Instant 必须落 ISO-8601 文本: " + json);
        assertFalse(json.contains("serialize failed"), "不允许再出现序列化失败占位: " + json);
    }

    @Test
    void durationFieldIsSerializedAsIsoText() {
        Object summarized = Summarizer.summarize(
                new ToolResultLike("retrieve_knowledge", Duration.ofMillis(1500), Map.of("k", "v")));

        String json = ObservationJson.toJson(summarized);
        assertTrue(json.contains("PT1.5S"), "Duration 必须落 ISO-8601 文本: " + json);
        assertFalse(json.contains("serialize failed"), "不允许再出现序列化失败占位: " + json);
    }

    @Test
    void collectionKeepsSizeAndPreview() {
        Object summarized = Summarizer.summarize(List.of("a", "b", "c", "d", "e"));

        String json = ObservationJson.toJson(summarized);
        assertTrue(json.contains("\"size\":5"), "集合摘要保留总数: " + json);
        assertFalse(json.contains("\"d\""), "超出 preview 上限的元素不进摘要: " + json);
    }

    @Test
    void oversizedJsonDegradesToValidTruncationMarker() {
        String big = "x".repeat(5000);
        String json = Summarizer.toJsonTruncated(Map.of("data", big), 100);

        assertTrue(json.contains("_truncated"), "超长降级标记: " + json);
        assertDoesNotThrow(() -> ObservationJson.gson().fromJson(json, Object.class),
                "降级结果必须是合法 JSON（不能是半截字符串）: " + json);
    }

    // ==================== 落 span 前的紧凑摘要（toCompactJson） ====================
    //
    // 2026-12-05：日志口径的宽摘要直接落到了 span 上，一条对话 trace 71 个 span 带了 1.5 MB 属性
    // （去重步骤入参 233 KB）。下面锁住落 span 前的再收紧：粒度与 telemetry.limits.summarize-* 无关、
    // 总长不超 maxSpanIo 预算、预算用尽后仍是合法 JSON。

    @Test
    void compactJsonKeepsSizeButOnlyThreePreviews() {
        // 模拟项目配置的宽摘要粒度：preview 能留 500 条
        Summarizer.configure(2000, 500, 100, true);
        try {
            Object summarized = Summarizer.summarize(Map.of("hits", IntStream.range(0, 20).boxed().toList()));

            String json = Summarizer.toCompactJson(summarized);

            assertEquals("{\"hits\":{\"size\":20,\"preview\":[0,1,2]},\"_truncated\":true}", json);
        } finally {
            Summarizer.configure(200, 3, 10, true);
        }
    }

    @Test
    void compactJsonOnRawCollectionKeepsFirstThreeAndFlagsTruncated() {
        String json = Summarizer.toCompactJson(Map.of("hits", IntStream.range(0, 20).boxed().toList()));

        assertEquals("{\"hits\":[0,1,2],\"_truncated\":true}", json);
    }

    @Test
    void compactJsonKeepsOnlyFirstTenKeys() {
        Map<String, Object> wide = new LinkedHashMap<>();
        for (int i = 1; i <= 12; i++) {
            wide.put("k" + i, i);
        }

        String json = Summarizer.toCompactJson(wide);

        assertEquals("{\"k1\":1,\"k2\":2,\"k3\":3,\"k4\":4,\"k5\":5,\"k6\":6,\"k7\":7,\"k8\":8,\"k9\":9,\"k10\":10,"
                + "\"_truncated\":true}", json);
    }

    @Test
    void compactJsonCapsSingleStringAtTwoHundredChars() {
        String json = Summarizer.toCompactJson(Map.of("content", "x".repeat(1000)));

        assertEquals("{\"content\":\"" + "x".repeat(200) + "…\"}", json);
    }

    @Test
    void compactJsonDoesNotSplitSurrogatePairWhenCapping() {
        // 199 个字母后面紧跟一个 emoji（代理对占 2 个 char）：第 200 个位置正好落在代理对中间
        String text = "a".repeat(199) + "\uD83D\uDE00" + "b".repeat(50);

        String json = Summarizer.toCompactJson(Map.of("content", text));

        assertEquals("{\"content\":\"" + "a".repeat(199) + "…\"}", json);
    }

    @Test
    void compactJsonStaysWithinSpanIoBudgetAsValidJson() {
        SpanIoLimits.configure(400, true);
        try {
            Map<String, Object> wide = new LinkedHashMap<>();
            for (int i = 1; i <= 10; i++) {
                wide.put("k" + i, "v".repeat(300));
            }

            String json = Summarizer.toCompactJson(wide);

            assertTrue(json.length() <= 400, "总长不超过预算: " + json.length());
            assertTrue(json.contains("\"k1\""), "放得下的键值对照常写: " + json);
            assertFalse(json.contains("\"k2\""), "放不下的键值对整个不写（不留半个）: " + json);
            assertTrue(json.contains("\"_truncated\":true"), "有内容被裁要有标记: " + json);
            assertDoesNotThrow(() -> ObservationJson.gson().fromJson(json, Object.class),
                    "预算用尽后仍须是合法 JSON: " + json);
        } finally {
            SpanIoLimits.configure(20000, true);
        }
    }

    @Test
    void compactJsonReplacesContainersBeyondDepthLimitWithEllipsis() {
        Map<String, Object> root = Map.of("a", Map.of("b", Map.of("c", Map.of("d", Map.of("e", "x")))));

        String json = Summarizer.toCompactJson(root);

        assertEquals("{\"a\":{\"b\":{\"c\":{\"d\":\"…\"}}},\"_truncated\":true}", json);
    }

    @Test
    void compactJsonKeepsRawPojoFields() {
        // 未开摘要时 exporter 直接给原始对象：字段照常展开，java.time 仍是 ISO-8601 文本
        String json = Summarizer.toCompactJson(new SlotsLike("token是什么", Instant.parse("2026-10-11T01:00:00Z")));

        assertTrue(json.contains("\"question\":\"token是什么\""), json);
        assertTrue(json.contains("\"updatedAt\":\"2026-10-11T01:00:00Z\""), json);
        assertFalse(json.contains("serialize failed"), json);
    }

    @Test
    void compactJsonWritesGsonTreeNullsAsNull() {
        JsonObject tree = new JsonObject();
        tree.addProperty("question", "token是什么");
        tree.add("updatedAt", JsonNull.INSTANCE);

        String json = Summarizer.toCompactJson(tree);

        assertEquals("{\"question\":\"token是什么\",\"updatedAt\":null}", json);
    }
}
