package com.jjx.ai.llmobservability.backends.openobserve.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveQueryClient;
import com.jjx.ai.llmobservability.backends.openobserve.dto.TraceLogEntry;
import com.jjx.ai.llmobservability.backends.openobserve.dto.TraceSpan;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * OpenObserve 可观测性标准 MCP 工具集（日志检索 / 报错聚类 / 链路耗时 / 应用健康诊断）。
 *
 * <p>既通过 Spring AI MCP Server 向外部客户端/IDE 暴露，也供同进程运维诊断 Agent 经
 * {@code ToolCallback} 契约消费；所有工具统一返回结构化 JSON 字符串。</p>
 */
public class OpenObserveMcpTools {

    private static final int DEFAULT_WINDOW_MINUTES = 60;
    private static final int MAX_WINDOW_MINUTES = 10_080;
    private static final int MAX_LIMIT = 200;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private static final double HEAP_WARN_PERCENT = 80.0;
    private static final double HEAP_CRITICAL_PERCENT = 90.0;
    private static final double CPU_WARN_PERCENT = 75.0;
    private static final double CPU_CRITICAL_PERCENT = 90.0;
    private static final double HIKARI_WARN_PERCENT = 85.0;
    private static final double ERROR_RATE_WARN = 0.03;
    private static final double ERROR_RATE_CRITICAL = 0.10;
    private static final double P95_WARN_MS = 2000.0;
    private static final double P95_CRITICAL_MS = 5000.0;
    private static final int ERROR_LOGS_WARN = 10;
    private static final int ERROR_LOGS_CRITICAL = 50;

    private final OpenObserveQueryClient queryClient;
    private final ObjectMapper objectMapper;

    public OpenObserveMcpTools(OpenObserveQueryClient queryClient, ObjectMapper objectMapper) {
        this.queryClient = queryClient;
        this.objectMapper = objectMapper;
    }

    @Tool(name = "oo_query_logs_by_trace",
            description = "按 traceId 精确串联查询 OpenObserve 全链路日志（时间倒序）")
    public String queryLogsByTrace(
            @ToolParam(description = "链路追踪 traceId") String traceId,
            @ToolParam(required = false, description = "返回日志条数上限，默认 50，最大 200") Integer limit) {
        if (!queryClient.isAvailable()) {
            return errorJson("OpenObserve 查询不可用: " + queryClient.unavailableReason());
        }
        if (traceId == null || traceId.isBlank()) {
            return errorJson("traceId 不能为空");
        }
        int effectiveLimit = clampInt(limit, 50, 1, MAX_LIMIT);
        List<TraceLogEntry> entries = queryClient.searchLogsByTraceId(traceId, effectiveLimit);

        List<Map<String, Object>> logs = new ArrayList<>(entries.size());
        for (TraceLogEntry entry : entries) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("timestamp", entry.timestamp());
            row.put("time", formatMicros(entry.timestamp()));
            row.put("level", entry.level());
            row.put("logger", entry.logger());
            row.put("thread", entry.thread());
            row.put("message", entry.message());
            row.put("traceId", entry.traceId());
            row.put("spanId", entry.spanId());
            if (entry.exceptionClass() != null && !entry.exceptionClass().isBlank()) {
                row.put("exceptionClass", entry.exceptionClass());
            }
            if (entry.exception() != null && !entry.exception().isBlank()) {
                row.put("exception", entry.exception());
            }
            logs.add(row);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("traceId", traceId.trim());
        response.put("count", logs.size());
        response.put("logs", logs);
        return toJson(response);
    }

    @Tool(name = "oo_search_logs",
            description = "按时间窗（ISO-8601）、服务名、日志级别（ERROR/WARN/INFO）与关键字检索 OpenObserve 业务日志")
    public String searchLogs(
            @ToolParam(required = false, description = "开始时间（ISO-8601），与 end 均缺省时按回溯窗口查询") String start,
            @ToolParam(required = false, description = "结束时间（ISO-8601），缺省为当前时间") String end,
            @ToolParam(required = false, description = "服务名（service_name）") String serviceName,
            @ToolParam(required = false, description = "日志级别（ERROR / WARN / INFO 等）") String level,
            @ToolParam(required = false, description = "日志正文关键字（模糊匹配 body）") String keyword,
            @ToolParam(required = false, description = "返回日志条数上限，默认 50，最大 200") Integer limit) {
        if (!queryClient.isAvailable()) {
            return errorJson("OpenObserve 查询不可用: " + queryClient.unavailableReason());
        }
        long startMs = parseIsoTimeOrZero(start);
        long endMs = parseIsoTimeOrZero(end);
        int effectiveLimit = clampInt(limit, 50, 1, MAX_LIMIT);

        List<Map<String, Object>> rawLogs = queryClient.searchRawLogs(
                startMs, endMs, serviceName, level, keyword, effectiveLimit);
        List<Map<String, Object>> logs = new ArrayList<>(rawLogs.size());
        for (Map<String, Object> record : rawLogs) {
            long tsUs = longField(record, "_timestamp");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("timestamp", tsUs);
            item.put("time", formatMicros(tsUs));
            item.put("level", stringField(record, "severity", "severity_text", "level"));
            item.put("serviceName", stringField(record, "service_name", "service"));
            item.put("logger", stringField(record, "instrumentation_library_name", "logger_name", "logger"));
            item.put("thread", stringField(record, "thread_name", "thread"));
            item.put("traceId", stringField(record, "trace_id", "traceid"));
            item.put("spanId", stringField(record, "span_id", "spanid"));
            item.put("body", stringField(record, "body", "message"));
            logs.add(item);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("count", logs.size());
        response.put("logs", logs);
        return toJson(response);
    }

    @Tool(name = "oo_top_error_patterns",
            description = "聚合统计时间窗内高频 ERROR 日志模式，按出现次数倒序返回 Top N 报错摘要")
    public String topErrorPatterns(
            @ToolParam(required = false, description = "服务名（service_name），为空表示全部服务") String serviceName,
            @ToolParam(required = false, description = "统计时间窗（分钟），默认 60，上限 10080（7 天）") Integer windowMinutes,
            @ToolParam(required = false, description = "返回 Top N 模式数，默认 10，最大 50") Integer limit) {
        if (!queryClient.isAvailable()) {
            return errorJson("OpenObserve 查询不可用: " + queryClient.unavailableReason());
        }
        int minutes = clampInt(windowMinutes, DEFAULT_WINDOW_MINUTES, 1, MAX_WINDOW_MINUTES);
        int topN = clampInt(limit, 10, 1, 50);
        long endMs = System.currentTimeMillis();
        long startMs = endMs - (long) minutes * 60_000L;

        List<Map<String, Object>> errorLogs = queryClient.searchRawLogs(
                startMs, endMs, serviceName, "ERROR", null, MAX_LIMIT);

        Map<String, ErrorPatternGroup> groups = new LinkedHashMap<>();
        for (Map<String, Object> record : errorLogs) {
            String logger = stringField(record, "instrumentation_library_name", "logger_name", "logger");
            String body = stringField(record, "body", "message");
            String traceId = stringField(record, "trace_id", "traceid");
            long tsUs = longField(record, "_timestamp");

            String normalizedBody = WHITESPACE.matcher(body).replaceAll(" ").trim();
            String summary;
            if (normalizedBody.isEmpty()) {
                summary = "(empty)";
            } else if (normalizedBody.length() > 120) {
                summary = normalizedBody.substring(0, 120);
            } else {
                summary = normalizedBody;
            }
            String groupKey = logger + "\n" + summary;

            ErrorPatternGroup group = groups.get(groupKey);
            if (group == null) {
                group = new ErrorPatternGroup(summary, logger, tsUs, traceId, truncateText(body, 300));
                groups.put(groupKey, group);
            } else {
                group.count++;
                if (tsUs > group.latestTimestampUs) {
                    group.latestTimestampUs = tsUs;
                    if (!traceId.isBlank()) {
                        group.sampleTraceId = traceId;
                    }
                    if (!body.isBlank()) {
                        group.sampleBody = truncateText(body, 300);
                    }
                } else if (group.sampleTraceId.isBlank() && !traceId.isBlank()) {
                    group.sampleTraceId = traceId;
                }
            }
        }

        List<ErrorPatternGroup> sorted = new ArrayList<>(groups.values());
        sorted.sort(Comparator.comparingInt((ErrorPatternGroup g) -> g.count).reversed()
                .thenComparing(Comparator.comparingLong((ErrorPatternGroup g) -> g.latestTimestampUs).reversed()));

        int resultSize = Math.min(topN, sorted.size());
        List<Map<String, Object>> patterns = new ArrayList<>(resultSize);
        for (int i = 0; i < resultSize; i++) {
            ErrorPatternGroup g = sorted.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("pattern", g.pattern);
            item.put("logger", g.logger);
            item.put("count", g.count);
            item.put("latestTime", formatMicros(g.latestTimestampUs));
            item.put("sampleTraceId", g.sampleTraceId);
            item.put("sampleBody", g.sampleBody);
            patterns.add(item);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("windowMinutes", minutes);
        response.put("sampledErrors", errorLogs.size());
        response.put("count", patterns.size());
        response.put("patterns", patterns);
        return toJson(response);
    }

    @Tool(name = "oo_query_trace_spans",
            description = "查询单条 trace 的完整 Span 列表，汇总 Span 总数、错误 Span 数及最慢 Top 5 Span（含慢 SQL）")
    public String queryTraceSpans(
            @ToolParam(description = "链路追踪 traceId") String traceId,
            @ToolParam(required = false, description = "最多拉取的 Span 条数，默认 100，最大 200") Integer limit) {
        if (!queryClient.isAvailable()) {
            return errorJson("OpenObserve 查询不可用: " + queryClient.unavailableReason());
        }
        if (traceId == null || traceId.isBlank()) {
            return errorJson("traceId 不能为空");
        }
        int effectiveLimit = clampInt(limit, 100, 1, MAX_LIMIT);
        List<TraceSpan> spans = queryClient.searchSpansByTraceId(traceId, effectiveLimit);

        int errorSpanCount = 0;
        List<Map<String, Object>> spanViews = new ArrayList<>(spans.size());
        for (TraceSpan span : spans) {
            Map<String, Object> attrs = span.attributes();
            if (attrs == null) {
                attrs = Map.of();
            }
            if (isErrorStatus(span.status(), attrs)) {
                errorSpanCount++;
            }
            String opName = span.operationName();
            if (opName == null || opName.isBlank()) {
                opName = span.name();
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("spanId", span.spanId());
            row.put("parentSpanId", span.parentSpanId());
            row.put("serviceName", span.serviceName());
            row.put("operationName", opName);
            row.put("startTimeUs", span.startTimeUs());
            row.put("durationMs", microsToMillis(span.durationUs()));
            row.put("status", span.status());
            String statusMessage = stringField(attrs, "status_message");
            if (!statusMessage.isBlank()) {
                row.put("statusMessage", statusMessage);
            }
            String dbQueryText = stringField(attrs, "db_query_text");
            if (!dbQueryText.isBlank()) {
                row.put("dbQueryText", dbQueryText);
            }
            spanViews.add(row);
        }

        List<TraceSpan> byDuration = new ArrayList<>(spans);
        byDuration.sort(Comparator.comparingLong(TraceSpan::durationUs).reversed());
        int slowCount = Math.min(5, byDuration.size());
        List<Map<String, Object>> slowestSpans = new ArrayList<>(slowCount);
        for (int i = 0; i < slowCount; i++) {
            TraceSpan span = byDuration.get(i);
            Map<String, Object> attrs = span.attributes();
            if (attrs == null) {
                attrs = Map.of();
            }
            String opName = span.operationName();
            if (opName == null || opName.isBlank()) {
                opName = span.name();
            }
            Map<String, Object> slowItem = new LinkedHashMap<>();
            slowItem.put("spanId", span.spanId());
            slowItem.put("serviceName", span.serviceName());
            slowItem.put("operationName", opName);
            slowItem.put("durationMs", microsToMillis(span.durationUs()));
            slowItem.put("status", span.status());
            String dbQueryText = stringField(attrs, "db_query_text");
            if (!dbQueryText.isBlank()) {
                slowItem.put("dbQueryText", dbQueryText);
            }
            slowestSpans.add(slowItem);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("traceId", traceId.trim());
        response.put("totalSpans", spans.size());
        response.put("errorSpans", errorSpanCount);
        response.put("slowestSpans", slowestSpans);
        response.put("spans", spanViews);
        return toJson(response);
    }

    @Tool(name = "oo_find_slow_traces",
            description = "查询时间窗内超过指定耗时阈值的慢 Span Top N，定位慢接口与慢 SQL")
    public String findSlowTraces(
            @ToolParam(required = false, description = "服务名（service_name），为空表示全部服务") String serviceName,
            @ToolParam(required = false, description = "最小耗时阈值（毫秒），默认 500") Long minDurationMs,
            @ToolParam(required = false, description = "查询时间窗（分钟），默认 60，上限 10080（7 天）") Integer windowMinutes,
            @ToolParam(required = false, description = "返回条数上限，默认 20，最大 200") Integer limit) {
        if (!queryClient.isAvailable()) {
            return errorJson("OpenObserve 查询不可用: " + queryClient.unavailableReason());
        }
        long thresholdMs = 500L;
        if (minDurationMs != null) {
            if (minDurationMs < 0L) {
                thresholdMs = 0L;
            } else {
                thresholdMs = minDurationMs;
            }
        }
        int minutes = clampInt(windowMinutes, DEFAULT_WINDOW_MINUTES, 1, MAX_WINDOW_MINUTES);
        int effectiveLimit = clampInt(limit, 20, 1, MAX_LIMIT);
        long endMs = System.currentTimeMillis();
        long startMs = endMs - (long) minutes * 60_000L;

        List<Map<String, Object>> rawSpans = queryClient.searchRawSpans(
                startMs, endMs, serviceName, thresholdMs * 1000L, effectiveLimit);

        List<Map<String, Object>> slowTraces = new ArrayList<>(rawSpans.size());
        for (Map<String, Object> record : rawSpans) {
            long durationUs = longField(record, "duration");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("traceId", stringField(record, "trace_id", "traceid"));
            item.put("spanId", stringField(record, "span_id", "spanid"));
            item.put("serviceName", stringField(record, "service_name", "service"));
            item.put("operationName", stringField(record, "operation_name", "name"));
            item.put("durationMs", microsToMillis(durationUs));
            item.put("status", stringField(record, "span_status", "status_code", "status"));
            String dbQueryText = stringField(record, "db_query_text");
            if (!dbQueryText.isBlank()) {
                item.put("dbQueryText", dbQueryText);
            }
            slowTraces.add(item);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("minDurationMs", thresholdMs);
        response.put("windowMinutes", minutes);
        response.put("count", slowTraces.size());
        response.put("slowTraces", slowTraces);
        return toJson(response);
    }

    @Tool(name = "oo_service_health_summary",
            description = "综合诊断服务运行状态：Span 延迟分位（P50/P95/P99/Max）与错误率、ERROR 日志数、JVM/CPU/连接池指标与流概览")
    public String serviceHealthSummary(
            @ToolParam(required = false, description = "服务名（service_name），为空表示全部服务") String serviceName,
            @ToolParam(required = false, description = "统计时间窗（分钟），默认 60，上限 10080（7 天）") Integer windowMinutes) {
        if (!queryClient.isAvailable()) {
            return errorJson("OpenObserve 查询不可用: " + queryClient.unavailableReason());
        }
        int minutes = clampInt(windowMinutes, DEFAULT_WINDOW_MINUTES, 1, MAX_WINDOW_MINUTES);
        long endMs = System.currentTimeMillis();
        long startMs = endMs - (long) minutes * 60_000L;

        // 1. 采样时间窗内最近 Span 计算延迟分位与错误率
        List<Map<String, Object>> rawSpans = queryClient.searchRecentSpans(
                startMs, endMs, serviceName, MAX_LIMIT);
        int sampleSpans = rawSpans.size();
        int errorSpans = 0;
        List<Double> durationsMs = new ArrayList<>(sampleSpans);
        for (Map<String, Object> span : rawSpans) {
            durationsMs.add(microsToMillis(longField(span, "duration")));
            String status = stringField(span, "span_status", "status_code", "status");
            if (isErrorStatus(status, span)) {
                errorSpans++;
            }
        }
        Collections.sort(durationsMs);

        double errorRate = 0.0;
        if (sampleSpans > 0) {
            errorRate = Math.round(((double) errorSpans / sampleSpans) * 10_000.0) / 10_000.0;
        }
        double maxMs = 0.0;
        if (!durationsMs.isEmpty()) {
            maxMs = durationsMs.get(durationsMs.size() - 1);
        }

        double p95Ms = percentile(durationsMs, 0.95);
        Map<String, Object> traceSummary = new LinkedHashMap<>();
        traceSummary.put("sampleSpans", sampleSpans);
        traceSummary.put("errorSpans", errorSpans);
        traceSummary.put("errorRate", errorRate);
        traceSummary.put("p50Ms", percentile(durationsMs, 0.50));
        traceSummary.put("p95Ms", p95Ms);
        traceSummary.put("p99Ms", percentile(durationsMs, 0.99));
        traceSummary.put("maxMs", maxMs);

        // 2. 采样时间窗内 ERROR 日志数
        List<Map<String, Object>> errorLogs = queryClient.searchRawLogs(
                startMs, endMs, serviceName, "ERROR", null, MAX_LIMIT);
        int sampledErrorLogs = errorLogs.size();
        Map<String, Object> logSummary = new LinkedHashMap<>();
        logSummary.put("sampledErrorLogs", sampledErrorLogs);

        // 3. 聚合关键运行时指标（JVM 内存 / CPU / HikariCP 连接池；流不存在或无数据时静默省略）
        Map<String, Object> metrics = collectRuntimeMetrics(serviceName, minutes);

        // 4. 基于工程阈值生成告警并判定整体健康状态
        List<Map<String, Object>> alerts = new ArrayList<>();
        Object jvmObj = metrics.get("jvm");
        if (jvmObj instanceof Map<?, ?> jvmMap) {
            Object heapUsageObj = jvmMap.get("heapUsagePercent");
            if (heapUsageObj instanceof Number heapUsageNum) {
                double heapUsagePercent = heapUsageNum.doubleValue();
                if (heapUsagePercent >= HEAP_CRITICAL_PERCENT) {
                    addAlert(alerts, "CRITICAL", "jvm.heapUsagePercent", heapUsagePercent, HEAP_CRITICAL_PERCENT,
                            "JVM 堆内存使用率达到 " + heapUsagePercent + "%（阈值 >= " + HEAP_CRITICAL_PERCENT + "%）");
                } else if (heapUsagePercent >= HEAP_WARN_PERCENT) {
                    addAlert(alerts, "WARN", "jvm.heapUsagePercent", heapUsagePercent, HEAP_WARN_PERCENT,
                            "JVM 堆内存使用率达到 " + heapUsagePercent + "%（阈值 >= " + HEAP_WARN_PERCENT + "%）");
                }
            }
        }
        Object cpuObj = metrics.get("cpu");
        if (cpuObj instanceof Map<?, ?> cpuMap) {
            Object cpuUsageObj = cpuMap.get("processUsagePercent");
            if (cpuUsageObj instanceof Number cpuUsageNum) {
                double processUsagePercent = cpuUsageNum.doubleValue();
                if (processUsagePercent >= CPU_CRITICAL_PERCENT) {
                    addAlert(alerts, "CRITICAL", "cpu.processUsagePercent", processUsagePercent, CPU_CRITICAL_PERCENT,
                            "进程 CPU 使用率达到 " + processUsagePercent + "%（阈值 >= " + CPU_CRITICAL_PERCENT + "%）");
                } else if (processUsagePercent >= CPU_WARN_PERCENT) {
                    addAlert(alerts, "WARN", "cpu.processUsagePercent", processUsagePercent, CPU_WARN_PERCENT,
                            "进程 CPU 使用率达到 " + processUsagePercent + "%（阈值 >= " + CPU_WARN_PERCENT + "%）");
                }
            }
        }
        Object hikariObj = metrics.get("hikari");
        if (hikariObj instanceof Map<?, ?> hikariMap) {
            Object pendingObj = hikariMap.get("pending");
            if (pendingObj instanceof Number pendingNum) {
                long pending = pendingNum.longValue();
                if (pending > 0L) {
                    addAlert(alerts, "CRITICAL", "hikari.pending", pending, 0L,
                            "HikariCP 存在 " + pending + " 个等待连接的线程（阈值 > 0）");
                }
            }
            Object usageObj = hikariMap.get("usagePercent");
            if (usageObj instanceof Number usageNum) {
                double hikariUsagePercent = usageNum.doubleValue();
                if (hikariUsagePercent >= HIKARI_WARN_PERCENT) {
                    addAlert(alerts, "WARN", "hikari.usagePercent", hikariUsagePercent, HIKARI_WARN_PERCENT,
                            "HikariCP 连接池使用率达到 " + hikariUsagePercent + "%（阈值 >= " + HIKARI_WARN_PERCENT + "%）");
                }
            }
        }
        if (sampleSpans > 0) {
            if (errorRate >= ERROR_RATE_CRITICAL) {
                addAlert(alerts, "CRITICAL", "traces.errorRate", errorRate, ERROR_RATE_CRITICAL,
                        "Span 错误率达到 " + errorRate + "（阈值 >= " + ERROR_RATE_CRITICAL + "）");
            } else if (errorRate >= ERROR_RATE_WARN) {
                addAlert(alerts, "WARN", "traces.errorRate", errorRate, ERROR_RATE_WARN,
                        "Span 错误率达到 " + errorRate + "（阈值 >= " + ERROR_RATE_WARN + "）");
            }
            if (p95Ms >= P95_CRITICAL_MS) {
                addAlert(alerts, "CRITICAL", "traces.p95Ms", p95Ms, P95_CRITICAL_MS,
                        "Span P95 延迟达到 " + p95Ms + "ms（阈值 >= " + P95_CRITICAL_MS + "ms）");
            } else if (p95Ms >= P95_WARN_MS) {
                addAlert(alerts, "WARN", "traces.p95Ms", p95Ms, P95_WARN_MS,
                        "Span P95 延迟达到 " + p95Ms + "ms（阈值 >= " + P95_WARN_MS + "ms）");
            }
        }
        if (sampledErrorLogs >= ERROR_LOGS_CRITICAL) {
            addAlert(alerts, "CRITICAL", "logs.sampledErrorLogs", sampledErrorLogs, ERROR_LOGS_CRITICAL,
                    "采样 ERROR 日志数达到 " + sampledErrorLogs + " 条（阈值 >= " + ERROR_LOGS_CRITICAL + "）");
        } else if (sampledErrorLogs >= ERROR_LOGS_WARN) {
            addAlert(alerts, "WARN", "logs.sampledErrorLogs", sampledErrorLogs, ERROR_LOGS_WARN,
                    "采样 ERROR 日志数达到 " + sampledErrorLogs + " 条（阈值 >= " + ERROR_LOGS_WARN + "）");
        }

        String status = "HEALTHY";
        for (Map<String, Object> alert : alerts) {
            if ("CRITICAL".equals(alert.get("level"))) {
                status = "CRITICAL";
                break;
            }
            status = "DEGRADED";
        }

        // 5. OpenObserve logs / traces 流概览
        Map<String, Object> streams = new LinkedHashMap<>();
        streams.put("logs", queryClient.listStreams("logs"));
        streams.put("traces", queryClient.listStreams("traces"));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("status", status);
        response.put("alerts", alerts);
        if (serviceName != null && !serviceName.isBlank()) {
            response.put("serviceName", serviceName.trim());
        }
        response.put("windowMinutes", minutes);
        response.put("traces", traceSummary);
        response.put("logs", logSummary);
        response.put("metrics", metrics);
        response.put("streams", streams);
        return toJson(response);
    }

    @Tool(name = "oo_llm_usage_summary",
            description = "统计时间窗内大模型（Chat/Embedding/Rerank）的调用量、Token 消耗、估算成本、延迟分位与错误率，按模型分组汇总")
    public String llmUsageSummary(
            @ToolParam(required = false, description = "服务名（service_name），为空表示全部服务") String serviceName,
            @ToolParam(required = false, description = "统计时间窗（分钟），默认 60，上限 10080（7 天）") Integer windowMinutes,
            @ToolParam(required = false, description = "最多采样的 Span 条数，默认 200，上限 200") Integer limit) {
        if (!queryClient.isAvailable()) {
            return errorJson("OpenObserve 查询不可用: " + queryClient.unavailableReason());
        }
        int minutes = clampInt(windowMinutes, DEFAULT_WINDOW_MINUTES, 1, MAX_WINDOW_MINUTES);
        int effectiveLimit = clampInt(limit, MAX_LIMIT, 1, MAX_LIMIT);
        long endMs = System.currentTimeMillis();
        long startMs = endMs - (long) minutes * 60_000L;

        List<Map<String, Object>> rawSpans = queryClient.searchLlmSpans(
                startMs, endMs, serviceName, effectiveLimit);

        Map<String, LlmModelStats> byModel = new LinkedHashMap<>();
        long totalInputTokens = 0L;
        long totalOutputTokens = 0L;
        long totalTokens = 0L;
        BigDecimal totalCost = BigDecimal.ZERO;
        int totalErrorCalls = 0;

        for (Map<String, Object> span : rawSpans) {
            String model = stringField(span, "gen_ai_request_model", "gen_ai_response_model", "operation_name");
            if (model.isBlank()) {
                model = "unknown";
            }
            LlmModelStats stats = byModel.get(model);
            if (stats == null) {
                stats = new LlmModelStats(model);
                byModel.put(model, stats);
            }

            long inputTokens = longField(span, "gen_ai_usage_input_tokens");
            if (inputTokens < 0L) {
                inputTokens = 0L;
            }
            long outputTokens = longField(span, "gen_ai_usage_output_tokens");
            if (outputTokens < 0L) {
                outputTokens = 0L;
            }
            long spanTotalTokens = longField(span, "gen_ai_usage_total_tokens");
            if (spanTotalTokens <= 0L) {
                spanTotalTokens = inputTokens + outputTokens;
            }
            Double costVal = doubleField(span, "gen_ai_usage_cost");
            BigDecimal spanCost = BigDecimal.ZERO;
            if (costVal != null && costVal > 0.0) {
                spanCost = BigDecimal.valueOf(costVal);
            }
            double durationMs = microsToMillis(longField(span, "duration"));
            String spanStatus = stringField(span, "span_status", "status_code", "status");
            boolean isError = isErrorStatus(spanStatus, span);

            stats.calls++;
            if (isError) {
                stats.errorCalls++;
                totalErrorCalls++;
            }
            stats.inputTokens += inputTokens;
            stats.outputTokens += outputTokens;
            stats.totalTokens += spanTotalTokens;
            stats.totalCost = stats.totalCost.add(spanCost);
            stats.durationSumMs += durationMs;
            stats.durationsMs.add(durationMs);

            totalInputTokens += inputTokens;
            totalOutputTokens += outputTokens;
            totalTokens += spanTotalTokens;
            totalCost = totalCost.add(spanCost);
        }

        List<LlmModelStats> sortedModels = new ArrayList<>(byModel.values());
        sortedModels.sort(Comparator.comparingInt((LlmModelStats s) -> s.calls).reversed()
                .thenComparing(s -> s.model));

        List<Map<String, Object>> models = new ArrayList<>(sortedModels.size());
        for (LlmModelStats stats : sortedModels) {
            Collections.sort(stats.durationsMs);
            double errorRate = Math.round(((double) stats.errorCalls / stats.calls) * 10_000.0) / 10_000.0;
            double avgMs = Math.round((stats.durationSumMs / stats.calls) * 100.0) / 100.0;
            double maxMs = stats.durationsMs.get(stats.durationsMs.size() - 1);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("model", stats.model);
            item.put("calls", stats.calls);
            item.put("errorCalls", stats.errorCalls);
            item.put("errorRate", errorRate);
            item.put("inputTokens", stats.inputTokens);
            item.put("outputTokens", stats.outputTokens);
            item.put("totalTokens", stats.totalTokens);
            item.put("totalCost", stats.totalCost.setScale(6, RoundingMode.HALF_UP).doubleValue());
            item.put("avgMs", avgMs);
            item.put("p50Ms", percentile(stats.durationsMs, 0.50));
            item.put("p95Ms", percentile(stats.durationsMs, 0.95));
            item.put("maxMs", maxMs);
            models.add(item);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        if (serviceName != null && !serviceName.isBlank()) {
            response.put("serviceName", serviceName.trim());
        }
        response.put("windowMinutes", minutes);
        response.put("sampledCalls", rawSpans.size());
        response.put("totalInputTokens", totalInputTokens);
        response.put("totalOutputTokens", totalOutputTokens);
        response.put("totalTokens", totalTokens);
        response.put("totalCost", totalCost.setScale(6, RoundingMode.HALF_UP).doubleValue());
        response.put("errorCalls", totalErrorCalls);
        response.put("models", models);
        return toJson(response);
    }

    private void addAlert(List<Map<String, Object>> alerts, String level, String metric,
                          Object value, Object threshold, String message) {
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("level", level);
        alert.put("metric", metric);
        alert.put("value", value);
        alert.put("threshold", threshold);
        alert.put("message", message);
        alerts.add(alert);
    }

    private Map<String, Object> collectRuntimeMetrics(String serviceName, int minutes) {
        Map<String, Object> metrics = new LinkedHashMap<>();

        // JVM 堆/非堆内存：结果已按 _timestamp DESC 排序，按 area + id 用 putIfAbsent 只保留最新一条
        List<Map<String, Object>> usedSamples = queryClient.queryRecentMetricSamples(
                "jvm_memory_used", serviceName, minutes, 50);
        Map<String, Double> heapUsedByPool = new LinkedHashMap<>();
        Map<String, Double> nonHeapUsedByPool = new LinkedHashMap<>();
        for (Map<String, Object> sample : usedSamples) {
            Double val = doubleField(sample, "value");
            if (val == null) {
                continue;
            }
            String area = stringField(sample, "area").trim();
            String poolId = stringField(sample, "id").trim();
            if (poolId.isEmpty()) {
                poolId = "default";
            }
            if ("heap".equalsIgnoreCase(area)) {
                heapUsedByPool.putIfAbsent(poolId, val);
            } else if ("nonheap".equalsIgnoreCase(area)) {
                nonHeapUsedByPool.putIfAbsent(poolId, val);
            }
        }

        List<Map<String, Object>> maxSamples = queryClient.queryRecentMetricSamples(
                "jvm_memory_max", serviceName, minutes, 50);
        Map<String, Double> heapMaxByPool = new LinkedHashMap<>();
        for (Map<String, Object> sample : maxSamples) {
            Double val = doubleField(sample, "value");
            if (val == null) {
                continue;
            }
            String area = stringField(sample, "area").trim();
            if (!"heap".equalsIgnoreCase(area)) {
                continue;
            }
            String poolId = stringField(sample, "id").trim();
            if (poolId.isEmpty()) {
                poolId = "default";
            }
            heapMaxByPool.putIfAbsent(poolId, val);
        }

        double heapUsedBytes = 0.0;
        Map<String, Double> heapPools = new LinkedHashMap<>();
        for (Map.Entry<String, Double> entry : heapUsedByPool.entrySet()) {
            double bytes = entry.getValue();
            if (bytes > 0.0) {
                heapUsedBytes += bytes;
                heapPools.put(entry.getKey(), bytesToMb(bytes));
            }
        }
        double nonHeapUsedBytes = 0.0;
        for (Double bytes : nonHeapUsedByPool.values()) {
            if (bytes > 0.0) {
                nonHeapUsedBytes += bytes;
            }
        }
        double heapMaxBytes = 0.0;
        for (Double bytes : heapMaxByPool.values()) {
            // G1 Eden/Survivor 无上限区域上报 -1.0，必须忽略以免抵消有效上限
            if (bytes > 0.0) {
                heapMaxBytes += bytes;
            }
        }

        Map<String, Object> jvmMap = new LinkedHashMap<>();
        Double heapUsedMb = null;
        if (heapUsedBytes > 0.0) {
            heapUsedMb = bytesToMb(heapUsedBytes);
            jvmMap.put("heapUsedMb", heapUsedMb);
        }
        if (heapMaxBytes > 0.0) {
            double heapMaxMb = bytesToMb(heapMaxBytes);
            if (heapMaxMb > 0.0) {
                jvmMap.put("heapMaxMb", heapMaxMb);
                if (heapUsedMb != null) {
                    jvmMap.put("heapUsagePercent", Math.round((heapUsedMb / heapMaxMb) * 10_000.0) / 100.0);
                }
            }
        }
        if (nonHeapUsedBytes > 0.0) {
            jvmMap.put("nonHeapUsedMb", bytesToMb(nonHeapUsedBytes));
        }
        if (!heapPools.isEmpty()) {
            jvmMap.put("heapPools", heapPools);
        }
        if (!jvmMap.isEmpty()) {
            metrics.put("jvm", jvmMap);
        }

        // 进程 CPU 使用率
        List<Map<String, Object>> cpuSamples = queryClient.queryRecentMetricSamples(
                "process_cpu_usage", serviceName, minutes, 5);
        if (!cpuSamples.isEmpty()) {
            Double cpuUsage = doubleField(cpuSamples.get(0), "value");
            if (cpuUsage != null && cpuUsage >= 0.0) {
                Map<String, Object> cpuMap = new LinkedHashMap<>();
                cpuMap.put("processUsagePercent", Math.round(cpuUsage * 10_000.0) / 100.0);
                metrics.put("cpu", cpuMap);
            }
        }

        // HikariCP 连接池
        String hikariPool = "";
        Map<String, Long> hikariValues = new LinkedHashMap<>();
        String[][] hikariStreams = {
                {"hikaricp_connections_active", "active"},
                {"hikaricp_connections", "total"},
                {"hikaricp_connections_max", "max"},
                {"hikaricp_connections_pending", "pending"}
        };
        for (String[] pair : hikariStreams) {
            List<Map<String, Object>> samples = queryClient.queryRecentMetricSamples(
                    pair[0], serviceName, minutes, 1);
            if (samples.isEmpty()) {
                continue;
            }
            Map<String, Object> sample = samples.get(0);
            Double val = doubleField(sample, "value");
            if (val == null || val < 0.0) {
                continue;
            }
            hikariValues.put(pair[1], Math.round(val));
            if (hikariPool.isEmpty()) {
                String pool = stringField(sample, "pool").trim();
                if (!pool.isEmpty()) {
                    hikariPool = pool;
                }
            }
        }
        if (!hikariValues.isEmpty()) {
            Map<String, Object> hikariMap = new LinkedHashMap<>();
            if (!hikariPool.isEmpty()) {
                hikariMap.put("pool", hikariPool);
            }
            hikariMap.putAll(hikariValues);
            Long active = hikariValues.get("active");
            Long max = hikariValues.get("max");
            if (active != null && max != null && max > 0L) {
                hikariMap.put("usagePercent", Math.round(((double) active / max) * 10_000.0) / 100.0);
            }
            metrics.put("hikari", hikariMap);
        }

        return metrics;
    }

    private double bytesToMb(double bytes) {
        return Math.round(bytes / (1024.0 * 1024.0) * 100.0) / 100.0;
    }

    private int clampInt(Integer value, int defaultVal, int min, int max) {
        if (value == null) {
            return defaultVal;
        }
        if (value < min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }

    private double percentile(List<Double> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0.0;
        }
        int idx = (int) Math.ceil(p * sorted.size()) - 1;
        if (idx < 0) {
            idx = 0;
        }
        if (idx >= sorted.size()) {
            idx = sorted.size() - 1;
        }
        return sorted.get(idx);
    }

    private double microsToMillis(long durationUs) {
        return Math.round((double) durationUs / 10.0) / 100.0;
    }

    private boolean isErrorStatus(String status, Map<String, Object> fields) {
        if (isErrorToken(status)) {
            return true;
        }
        if (fields == null || fields.isEmpty()) {
            return false;
        }
        if (isErrorToken(stringField(fields, "span_status"))) {
            return true;
        }
        return isErrorToken(stringField(fields, "status_code"));
    }

    private boolean isErrorToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String upper = token.trim().toUpperCase(Locale.ROOT);
        return "ERROR".equals(upper) || "STATUS_CODE_ERROR".equals(upper) || "2".equals(upper);
    }

    private String stringField(Map<String, Object> map, String... keys) {
        if (map == null || map.isEmpty()) {
            return "";
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                String text = String.valueOf(val);
                if (!text.isBlank()) {
                    return text;
                }
            }
        }
        return "";
    }

    private long longField(Map<String, Object> map, String key) {
        if (map == null) {
            return 0L;
        }
        Object val = map.get(key);
        if (val instanceof Number number) {
            return number.longValue();
        }
        if (val != null) {
            try {
                return Long.parseLong(String.valueOf(val).trim());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private Double doubleField(Map<String, Object> map, String key) {
        if (map == null) {
            return null;
        }
        Object val = map.get(key);
        if (val instanceof Number number) {
            double d = number.doubleValue();
            if (Double.isFinite(d)) {
                return d;
            }
            return null;
        }
        if (val != null) {
            try {
                double d = Double.parseDouble(String.valueOf(val).trim());
                if (Double.isFinite(d)) {
                    return d;
                }
                return null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private String formatMicros(long epochMicros) {
        if (epochMicros <= 0L) {
            return "";
        }
        return Instant.ofEpochMilli(epochMicros / 1000L).toString();
    }

    private long parseIsoTimeOrZero(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        String text = raw.trim();
        try {
            return OffsetDateTime.parse(text).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            // 继续尝试无偏移量格式
        }
        try {
            return Instant.parse(text).toEpochMilli();
        } catch (Exception ignored) {
            // 继续尝试本地时间格式
        }
        try {
            return LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            // 继续尝试仅日期格式
        }
        try {
            return LocalDate.parse(text).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private String truncateText(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen) + "...";
    }

    private String errorJson(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", message);
        return toJson(body);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("OpenObserve MCP 工具响应序列化失败: " + e.getMessage(), e);
        }
    }

    private static final class ErrorPatternGroup {
        final String pattern;
        final String logger;
        int count;
        long latestTimestampUs;
        String sampleTraceId;
        String sampleBody;

        ErrorPatternGroup(String pattern, String logger, long latestTimestampUs,
                          String sampleTraceId, String sampleBody) {
            this.pattern = pattern;
            this.logger = logger;
            this.count = 1;
            this.latestTimestampUs = latestTimestampUs;
            this.sampleTraceId = sampleTraceId;
            this.sampleBody = sampleBody;
        }
    }

    private static final class LlmModelStats {
        final String model;
        int calls;
        int errorCalls;
        long inputTokens;
        long outputTokens;
        long totalTokens;
        BigDecimal totalCost = BigDecimal.ZERO;
        double durationSumMs;
        final List<Double> durationsMs = new ArrayList<>();

        LlmModelStats(String model) {
            this.model = model;
        }
    }
}
