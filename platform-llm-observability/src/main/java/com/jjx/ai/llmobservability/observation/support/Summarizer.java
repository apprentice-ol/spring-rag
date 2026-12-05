package com.jjx.ai.llmobservability.observation.support;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.jjx.ai.llmobservability.observation.processor.SummarizeProcessor;

import java.lang.reflect.Array;
import java.util.*;

/**
 * 把任意对象摘要成观测友好（span attribute / 日志）的小对象，防止大 payload 膨胀。
 *
 * <p><b>所属维度</b>：转（processor 层工具，被 {@link SummarizeProcessor} 与 llm 集成调用）。</p>
 *
 * <p><b>职责</b>：String 截断；Number/Boolean/Character 原样；Collection/数组记 size + 前 N 条预览；
 * Map 取前 N entry；其余对象 Gson 转 JsonElement 后递归摘要，序列化失败降级 {@code {type, error}}。</p>
 *
 * <p><b>可配置</b>：三个摘要粒度默认 200/3/10，可经 {@code telemetry.limits.summarize-*} 覆盖
 * （TelemetryAutoConfiguration 启动期调 {@link #configure}，启动后不再变更）。</p>
 */
public final class Summarizer {
    private static volatile int maxString = 200;
    private static volatile int maxPreview = 3;
    private static volatile int maxMapEntries = 10;
    private static volatile boolean summarizeEnabled = true;

    private Summarizer() {
    }

    public static boolean isSummarizeEnabled() {
        return summarizeEnabled;
    }

    /** 覆盖摘要粒度与开关（启动期配置一次；非正值忽略）。 */
    public static void configure(int newMaxString, int newMaxPreview, int newMaxMapEntries, boolean newSummarizeEnabled) {
        if (newMaxString > 0) {
            maxString = newMaxString;
        }
        if (newMaxPreview > 0) {
            maxPreview = newMaxPreview;
        }
        if (newMaxMapEntries > 0) {
            maxMapEntries = newMaxMapEntries;
        }
        summarizeEnabled = newSummarizeEnabled;
    }

    public static Object summarize(Object o) {
        if (!summarizeEnabled) {
            return o;
        }
        if (o == null) {
            return null;
        }
        if (o instanceof CharSequence c) {
            return truncate(c.toString(), maxString);
        }
        if (o instanceof Number || o instanceof Boolean || o instanceof Character) {
            return o;
        }
        if (o instanceof Collection<?> coll) {
            return summarizeCollection(coll);
        }
        if (o instanceof Map<?, ?> map) {
            return summarizeMap(map);
        }
        if (o.getClass().isArray()) {
            return summarizeArray(o);
        }
        try {
            return summarizeJsonElement(ObservationJson.toJsonTree(o));
        } catch (Exception e) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", o.getClass().getSimpleName());
            m.put("error", "serialize failed: " + e.getMessage());
            return m;
        }
    }

    /** 把方法参数数组摘要成 {@code {paramName:..}}，null/空数组返回 null。 */
    public static Object summarizeArgs(Object[] args, String[] paramNames) {
        if (args == null || args.length == 0) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (!summarizeEnabled) {
            for (int i = 0; i < args.length; i++) {
                String name = (paramNames != null && i < paramNames.length
                        && paramNames[i] != null && !paramNames[i].isBlank())
                        ? paramNames[i] : "arg" + i;
                out.put(name, args[i]);
            }
            return out;
        }
        for (int i = 0; i < args.length; i++) {
            String name = (paramNames != null && i < paramNames.length
                    && paramNames[i] != null && !paramNames[i].isBlank())
                    ? paramNames[i] : "arg" + i;
            out.put(name, summarize(args[i]));
        }
        return out;
    }

    private static Object summarizeCollection(Collection<?> coll) {
        List<Object> preview = new ArrayList<>();
        for (Object e : coll) {
            if (preview.size() >= maxPreview) {
                break;
            }
            preview.add(summarize(e));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("size", coll.size());
        m.put("preview", preview);
        return m;
    }

    private static Object summarizeMap(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (out.size() >= maxMapEntries) {
                break;
            }
            out.put(String.valueOf(e.getKey()), summarize(e.getValue()));
        }
        return out;
    }

    private static Object summarizeArray(Object array) {
        int len = Array.getLength(array);
        List<Object> preview = new ArrayList<>();
        for (int i = 0; i < len && preview.size() < maxPreview; i++) {
            preview.add(summarize(Array.get(array, i)));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("size", len);
        m.put("preview", preview);
        return m;
    }

    private static Object summarizeJsonElement(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                return p.getAsNumber();
            }
            return truncate(p.getAsString(), maxString);
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            List<Object> preview = new ArrayList<>();
            for (int i = 0; i < arr.size() && preview.size() < maxPreview; i++) {
                preview.add(summarizeJsonElement(arr.get(i)));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("size", arr.size());
            m.put("preview", preview);
            return m;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            Map<String, Object> m = new LinkedHashMap<>();
            int n = 0;
            for (String key : obj.keySet()) {
                if (n++ >= maxMapEntries) {
                    break;
                }
                m.put(key, summarizeJsonElement(obj.get(key)));
            }
            return m;
        }
        return el.toString();
    }

    /** 序列化为 JSON；超长降级为 {@code {_truncated}}（而非 substring 截断损坏 JSON）。null 返回 null。 */
    public static String toJsonTruncated(Object o, int max) {
        if (o == null) {
            return null;
        }
        String json = ObservationJson.toJson(o);
        if (json.length() <= max) {
            return json;
        }
        return "{\"_truncated\":true,\"length\":" + json.length() + "}";
    }

    // ==================== span 属性用的紧凑摘要 ====================

    /** 紧凑摘要：单个字符串的上限。 */
    private static final int COMPACT_MAX_STRING = 200;
    /** 紧凑摘要：数组 / 集合保留的元素个数。 */
    private static final int COMPACT_MAX_ITEMS = 3;
    /** 紧凑摘要：对象保留的键数。 */
    private static final int COMPACT_MAX_ENTRIES = 10;
    /** 紧凑摘要：最大嵌套层数（顶层为 0 层）。 */
    private static final int COMPACT_MAX_DEPTH = 4;
    /** 预算里留给括号收尾（最多 4 层）与截断标记 {@code ,"_truncated":true} 的字符数。 */
    private static final int COMPACT_RESERVE = 24;

    /**
     * 落到 span 属性上的 step IO：把 {@link #summarize} 的结果再收成紧凑 JSON。
     *
     * <p>为什么单独收一遍：日志用的摘要粒度（{@code telemetry.limits.summarize-*}）面向排查，可以很宽；
     * 落到 span 上就太大了——2026-12-05 实测一条对话 trace 的 71 个 span 带了 1.5 MB 属性，去重步骤的入参
     * 就有 233 KB。而 {@link SpanIoLimits} 的截断只对字符串生效，摘要后的 Map 不受限。
     * 这里写死一组小粒度：字符串 ≤200 字符、数组只留前 3 个、对象只留前 10 个键、嵌套 ≤4 层，
     * 总长不超过 {@link SpanIoLimits#maxSpanIo()}：放不下的键值对整个不写，只把括号收尾，输出始终是合法 JSON。
     * 顶层对象有内容被裁掉时追加 {@code "_truncated":true}。完整内容在结构化日志里。
     * 流式回答原文（{@code outputRaw}）不走这里，由 SpanAttributeExporter 原样落——最终回答要靠它
     * 从 rag.answer 带到根 span 与入口 span。</p>
     *
     * @param node 通常是已摘要的结构（Map / Collection / 标量）；未开摘要时的原始对象也能处理
     */
    public static String toCompactJson(Object node) {
        int budget = SpanIoLimits.isTruncateEnabled() ? SpanIoLimits.maxSpanIo() : Integer.MAX_VALUE;
        CompactWriter writer = new CompactWriter(budget);
        writer.write(node, 0);
        String json = writer.out.toString();
        // 只在顶层是对象时补标记（18 个字符），数组与标量保持原样
        if (writer.truncated && json.startsWith("{") && json.length() + 18 <= budget) {
            String separator = json.length() > 2 ? "," : "";
            json = json.substring(0, json.length() - 1) + separator + "\"_truncated\":true}";
        }
        return json;
    }

    /**
     * 带字符预算的紧凑 JSON 写入器（{@link #toCompactJson} 的实现）。
     * 入参通常是已摘要的结构，也兼容未开摘要时的原始对象与 Gson 树。
     */
    private static final class CompactWriter {

        private final StringBuilder out = new StringBuilder();
        /** 内容长度的上限（总预算减去收尾预留）；各层共用同一个绝对位置。 */
        private final int limit;
        /** 预算用尽：此后各层只把自己的括号收尾。 */
        private boolean exhausted;
        /** 有内容因为粒度上限或预算没写进去。 */
        private boolean truncated;

        private CompactWriter(int budget) {
            this.limit = budget - COMPACT_RESERVE;
        }

        private void write(Object node, int depth) {
            if (node == null || node instanceof JsonNull) {
                out.append("null");
            } else if (node instanceof Map<?, ?> map) {
                writeObject(map.entrySet(), map.size(), depth);
            } else if (node instanceof JsonObject object) {
                writeObject(object.entrySet(), object.size(), depth);
            } else if (node instanceof Collection<?> collection) {
                writeArray(collection, collection.size(), depth);
            } else if (node instanceof JsonArray array) {
                writeArray(array, array.size(), depth);
            } else if (node instanceof JsonPrimitive primitive) {
                if (primitive.isString()) {
                    writeString(primitive.getAsString());
                } else {
                    out.append(primitive);
                }
            } else if (node instanceof Number || node instanceof Boolean) {
                out.append(node);
            } else if (node instanceof CharSequence) {
                writeString(node.toString());
            } else {
                // 未开摘要时的原始对象：先转成 JSON 树再写；转不了就按字符串兜底
                try {
                    write(ObservationJson.toJsonTree(node), depth);
                } catch (Exception e) {
                    writeString(String.valueOf(node));
                }
            }
        }

        private void writeObject(Iterable<? extends Map.Entry<?, ?>> entries, int size, int depth) {
            if (tooDeep(depth)) {
                return;
            }
            out.append('{');
            int written = 0;
            for (Map.Entry<?, ?> entry : entries) {
                if (exhausted || written >= COMPACT_MAX_ENTRIES) {
                    break;
                }
                int mark = out.length();
                if (written > 0) {
                    out.append(',');
                }
                writeString(String.valueOf(entry.getKey()));
                out.append(':');
                write(entry.getValue(), depth + 1);
                if (budgetSpent(mark)) {
                    break;
                }
                written++;
            }
            out.append('}');
            if (written < size) {
                truncated = true;
            }
        }

        private void writeArray(Iterable<?> items, int size, int depth) {
            if (tooDeep(depth)) {
                return;
            }
            out.append('[');
            int written = 0;
            for (Object item : items) {
                if (exhausted || written >= COMPACT_MAX_ITEMS) {
                    break;
                }
                int mark = out.length();
                if (written > 0) {
                    out.append(',');
                }
                write(item, depth + 1);
                if (budgetSpent(mark)) {
                    break;
                }
                written++;
            }
            out.append(']');
            if (written < size) {
                truncated = true;
            }
        }

        /** 嵌套过深的容器只写一个省略号。返回 true 表示已处理，调用方直接返回。 */
        private boolean tooDeep(int depth) {
            if (depth < COMPACT_MAX_DEPTH) {
                return false;
            }
            writeString("…");
            truncated = true;
            return true;
        }

        /**
         * 一个键值对 / 元素写完后调用。嵌套容器因预算被裁过也算写成了（它自身在预算内），本层随之收尾；
         * 字符串 / 标量超出上限则把整个键值对撤回到 {@code mark}。返回 true 表示预算用尽，本层不再写。
         */
        private boolean budgetSpent(int mark) {
            if (!exhausted && out.length() > limit) {
                out.setLength(mark);
                exhausted = true;
                truncated = true;
            }
            return exhausted;
        }

        private void writeString(String value) {
            String text = value;
            if (value.length() > COMPACT_MAX_STRING) {
                int end = COMPACT_MAX_STRING;
                // 不把代理对（emoji 碎片）切成两半
                if (Character.isHighSurrogate(value.charAt(end - 1))) {
                    end--;
                }
                text = value.substring(0, end) + "…";
            }
            // 交给 Gson 转义并加引号
            out.append(new JsonPrimitive(text));
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
