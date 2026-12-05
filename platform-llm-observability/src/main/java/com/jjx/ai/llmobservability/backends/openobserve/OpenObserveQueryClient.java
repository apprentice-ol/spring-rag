package com.jjx.ai.llmobservability.backends.openobserve;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jjx.ai.llmobservability.backends.openobserve.dto.TraceLogEntry;
import com.jjx.ai.llmobservability.backends.openobserve.dto.TraceSpan;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

/**
 * OpenObserve 统一查询客户端（读取侧，覆盖 logs / traces / metrics / streams）。
 *
 * <p>POST SQL 到 {@code /api/{org}/_search}，GET 流列表到 {@code /api/{org}/streams}。
 * 认证、端点、stream 名复用 {@link OpenObserveProperties}。</p>
 *
 * <p><b>边界</b>：只做读取查询，不参与采集热路径；查询失败/超时一律捕获并记录 warn，
 * 返回空集合/空 Map，不抛未捕获异常阻断诊断或调用方流程。</p>
 */
@Slf4j
public class OpenObserveQueryClient {

    private static final int MAX_QUERY_LIMIT = 200;

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE =
            new TypeReference<>() {
            };

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /**
     * span 记录中已单独映射到 TraceSpan 顶层字段、不再重复进 attributes 的键。
     * 注意保留 status_code / span_status / status_message / db_query_text 进入 attributes，
     * 便于诊断工具和调用方直接提取错误详情与慢 SQL。
     */
    private static final Set<String> KNOWN_SPAN_FIELDS = Set.of(
            "trace_id", "span_id", "parent_span_id", "reference_parent_span_id",
            "name", "service_name", "operation_name", "start_time", "end_time",
            "duration", "status", "_timestamp", "timestamp",
            "traceid", "spanid", "parentspanid", "service");

    private final OpenObserveProperties properties;
    private final ObjectMapper objectMapper;

    public OpenObserveQueryClient(OpenObserveProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public OpenObserveProperties getProperties() {
        return properties;
    }

    public boolean isAvailable() {
        return unavailableReason() == null;
    }

    public String unavailableReason() {
        if (properties == null) {
            return "telemetry.openobserve 配置缺失";
        }
        if (!properties.isQueryEnabled()) {
            return "telemetry.openobserve.query-enabled=false";
        }
        if (!hasText(properties.getUrl())) {
            return "telemetry.openobserve.url 为空";
        }
        return null;
    }

    /**
     * 按 traceId 查日志，按时间倒序（最近优先）。
     */
    public List<TraceLogEntry> searchLogsByTraceId(String traceId, int limit) {
        String safe = sanitizeId(traceId);
        if (safe.isBlank()) {
            return List.of();
        }
        // 单字段 trace_id：OO 对 SQL 里的未知字段强校验——只要流 schema 缺任一候选就会整条 400
        String sql = "SELECT * FROM \"" + resolveLogStream() + "\" WHERE "
                + "trace_id='" + safe + "'"
                + " ORDER BY _timestamp DESC LIMIT " + clampLimit(limit);
        long[] windowUs = resolveWindowUs(0L, 0L);
        JsonNode response = executeSql(sql, null, windowUs[0], windowUs[1]);
        if (response == null) {
            return List.of();
        }
        return parseLogHits(response);
    }

    /**
     * 按 traceId 查 span 链路，按开始时间正序。
     */
    public List<TraceSpan> searchSpansByTraceId(String traceId, int limit) {
        String safe = sanitizeId(traceId);
        if (safe.isBlank()) {
            return List.of();
        }
        String sql = "SELECT * FROM \"" + resolveTraceStream() + "\" WHERE "
                + "trace_id='" + safe + "' ORDER BY start_time ASC LIMIT " + clampLimit(limit);
        long[] windowUs = resolveWindowUs(0L, 0L);
        JsonNode response = executeSql(sql, "traces", windowUs[0], windowUs[1]);
        if (response == null) {
            return List.of();
        }
        return parseSpanHits(response);
    }

    /**
     * 条件检索原始日志记录（按 _timestamp 倒序）。
     */
    public List<Map<String, Object>> searchRawLogs(long startMs, long endMs,
                                                   String serviceName, String level,
                                                   String keyword, int limit) {
        int effectiveLimit = clampLimit(limit);
        List<String> conditions = new ArrayList<>();
        if (hasText(serviceName)) {
            conditions.add("service_name = '" + sqlEscape(serviceName.trim()) + "'");
        }
        if (hasText(level)) {
            conditions.add("severity = '" + sqlEscape(level.trim().toUpperCase(Locale.ROOT)) + "'");
        }
        if (hasText(keyword)) {
            conditions.add("body LIKE '%" + sqlEscape(keyword.trim()) + "%'");
        }
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT * FROM \"").append(resolveLogStream()).append('"');
        if (!conditions.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", conditions));
        }
        sql.append(" ORDER BY _timestamp DESC LIMIT ").append(effectiveLimit);

        long[] windowUs = resolveWindowUs(startMs, endMs);
        JsonNode response = executeSql(sql.toString(), null, windowUs[0], windowUs[1]);
        if (response == null) {
            return List.of();
        }
        return parseRawHits(response);
    }

    /**
     * 条件检索原始 Span 记录（按 duration 倒序，便于慢调用排查）。
     */
    public List<Map<String, Object>> searchRawSpans(long startMs, long endMs,
                                                    String serviceName, long minDurationUs,
                                                    int limit) {
        int effectiveLimit = clampLimit(limit);
        List<String> conditions = new ArrayList<>();
        if (hasText(serviceName)) {
            conditions.add("service_name = '" + sqlEscape(serviceName.trim()) + "'");
        }
        if (minDurationUs > 0L) {
            conditions.add("duration >= " + minDurationUs);
        }
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT * FROM \"").append(resolveTraceStream()).append('"');
        if (!conditions.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", conditions));
        }
        sql.append(" ORDER BY duration DESC LIMIT ").append(effectiveLimit);

        long[] windowUs = resolveWindowUs(startMs, endMs);
        JsonNode response = executeSql(sql.toString(), "traces", windowUs[0], windowUs[1]);
        if (response == null) {
            return List.of();
        }
        return parseRawHits(response);
    }

    /**
     * 条件检索最近时间窗内的原始 Span 记录（按 _timestamp 倒序，便于延迟分位与错误率无偏采样）。
     */
    public List<Map<String, Object>> searchRecentSpans(long startMs, long endMs,
                                                       String serviceName, int limit) {
        int effectiveLimit = clampLimit(limit);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT * FROM \"").append(resolveTraceStream()).append('"');
        if (hasText(serviceName)) {
            sql.append(" WHERE service_name = '").append(sqlEscape(serviceName.trim())).append('\'');
        }
        sql.append(" ORDER BY _timestamp DESC LIMIT ").append(effectiveLimit);

        long[] windowUs = resolveWindowUs(startMs, endMs);
        JsonNode response = executeSql(sql.toString(), "traces", windowUs[0], windowUs[1]);
        if (response == null) {
            return List.of();
        }
        return parseRawHits(response);
    }

    /**
     * 检索时间窗内的大模型相关 Span（Chat / Embedding / Rerank，按 _timestamp 倒序）。
     */
    public List<Map<String, Object>> searchLlmSpans(long startMs, long endMs,
                                                    String serviceName, int limit) {
        int effectiveLimit = clampLimit(limit);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT * FROM \"").append(resolveTraceStream()).append('"');
        sql.append(" WHERE (operation_name LIKE 'chat%' OR operation_name LIKE 'embedding%' OR operation_name LIKE 'rag.rerank%')");
        if (hasText(serviceName)) {
            sql.append(" AND service_name = '").append(sqlEscape(serviceName.trim())).append('\'');
        }
        sql.append(" ORDER BY _timestamp DESC LIMIT ").append(effectiveLimit);

        long[] windowUs = resolveWindowUs(startMs, endMs);
        JsonNode response = executeSql(sql.toString(), "traces", windowUs[0], windowUs[1]);
        if (response == null) {
            return List.of();
        }
        return parseRawHits(response);
    }

    /**
     * 列出 OpenObserve 中指定类型的流及其文档量（GET {url}/streams?type={type}）。
     */
    public List<Map<String, Object>> listStreams(String type) {
        String path = "/streams";
        if (hasText(type)) {
            path = path + "?type=" + URLEncoder.encode(type.trim(), StandardCharsets.UTF_8);
        }
        JsonNode root = executeGet(path);
        if (root == null) {
            return List.of();
        }
        JsonNode list = root.path("list");
        if (!list.isArray()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(list.size());
        for (JsonNode item : list) {
            String name = item.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("docCount", item.path("stats").path("doc_num").asLong(0L));
            out.add(row);
        }
        return out;
    }

    /**
     * 查询指定 metric stream 最近时间窗内的多条样本（按 _timestamp 倒序）；流不存在或 400/404 时静默返回空列表。
     */
    public List<Map<String, Object>> queryRecentMetricSamples(String streamName, String serviceName,
                                                              int windowMinutes, int limit) {
        if (!hasText(streamName)) {
            return List.of();
        }
        String safeStream = streamName.trim().replaceAll("[^A-Za-z0-9_.-]", "");
        if (safeStream.isBlank()) {
            return List.of();
        }
        int minutes = windowMinutes;
        if (minutes <= 0) {
            minutes = 60;
        }
        int effectiveLimit = clampLimit(limit);
        long endMs = System.currentTimeMillis();
        long startMs = endMs - (long) minutes * 60_000L;
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT * FROM \"").append(safeStream).append('"');
        if (hasText(serviceName)) {
            sql.append(" WHERE service_name = '").append(sqlEscape(serviceName.trim())).append('\'');
        }
        sql.append(" ORDER BY _timestamp DESC LIMIT ").append(effectiveLimit);
        JsonNode response = executeSql(sql.toString(), "metrics", startMs * 1000L, endMs * 1000L);
        if (response == null) {
            return List.of();
        }
        return parseRawHits(response);
    }

    /**
     * 查询指定 metric stream 最近时间窗内的最新一条样本；流不存在或 400/404 时静默返回空 Map。
     */
    public Map<String, Object> queryLatestMetricSample(String streamName, String serviceName, int windowMinutes) {
        if (!hasText(streamName)) {
            return Map.of();
        }
        String safeStream = streamName.trim().replaceAll("[^A-Za-z0-9_.-]", "");
        if (safeStream.isBlank()) {
            return Map.of();
        }
        int minutes = windowMinutes;
        if (minutes <= 0) {
            minutes = 60;
        }
        long endMs = System.currentTimeMillis();
        long startMs = endMs - (long) minutes * 60_000L;
        String sql = "SELECT * FROM \"" + safeStream + "\" ORDER BY _timestamp DESC LIMIT 5";
        JsonNode response = executeSql(sql, "metrics", startMs * 1000L, endMs * 1000L);
        if (response == null) {
            return Map.of();
        }
        List<Map<String, Object>> hits = parseRawHits(response);
        if (hits.isEmpty()) {
            return Map.of();
        }
        if (hasText(serviceName)) {
            String targetService = serviceName.trim();
            for (Map<String, Object> hit : hits) {
                Object svc = hit.get("service_name");
                if (svc == null) {
                    svc = hit.get("service");
                }
                if (svc != null && targetService.equals(String.valueOf(svc))) {
                    return hit;
                }
            }
        }
        return hits.get(0);
    }

    /**
     * 执行一次 OpenObserve SQL 查询（protected 便于单元测试子类化 stub）。
     */
    protected JsonNode executeSql(String sql, String type, long startUs, long endUs) {
        if (!isAvailable()) {
            log.warn("[OpenObserve] 跳过查询（不可用）：{}", unavailableReason());
            return null;
        }
        try {
            ObjectNode queryNode = objectMapper.createObjectNode();
            queryNode.put("sql", sql);
            queryNode.put("start_time", startUs);
            queryNode.put("end_time", endUs);
            ObjectNode body = objectMapper.createObjectNode();
            body.set("query", queryNode);
            String bodyJson = objectMapper.writeValueAsString(body);

            String url = normalizedBaseUrl() + "/_search";
            if (hasText(type)) {
                url = url + "?type=" + URLEncoder.encode(type.trim(), StandardCharsets.UTF_8);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("Authorization", basicAuth())
                    .POST(HttpRequest.BodyPublishers.ofString(bodyJson, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                // metrics 流常因尚未采集到某指标而不存在（400/404），降级为 debug 避免诊断刷屏
                if ("metrics".equals(type) && (status == 400 || status == 404)) {
                    log.debug("[OpenObserve] metrics 流查询未命中 status={} sql={}", status, sql);
                } else {
                    log.warn("[OpenObserve] 查询失败 status={} body={}", status, response.body());
                }
                return null;
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode code = root.path("code");
            if (code.isNumber() && code.asInt() != 0) {
                if ("metrics".equals(type)) {
                    log.debug("[OpenObserve] metrics 查询被拒 code={} message={}",
                            code.asInt(), root.path("message").asText());
                } else {
                    log.warn("[OpenObserve] 查询被拒 code={} message={}",
                            code.asInt(), root.path("message").asText());
                }
                return null;
            }
            return root;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("[OpenObserve] 查询异常 sql={}: {}", sql, e.getMessage());
            return null;
        }
    }

    /**
     * 执行一次 OpenObserve REST GET 查询（protected 便于单元测试子类化 stub）。
     */
    protected JsonNode executeGet(String relativePath) {
        if (!isAvailable()) {
            log.warn("[OpenObserve] 跳过 GET 请求（不可用）：{}", unavailableReason());
            return null;
        }
        try {
            String url = normalizedBaseUrl() + relativePath;
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", basicAuth())
                    .GET()
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("[OpenObserve] GET 失败 path={} status={} body={}",
                        relativePath, response.statusCode(), response.body());
                return null;
            }
            return objectMapper.readTree(response.body());
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("[OpenObserve] GET 异常 path={}: {}", relativePath, e.getMessage());
            return null;
        }
    }

    private List<TraceLogEntry> parseLogHits(JsonNode root) {
        JsonNode hits = root.path("hits");
        if (!hits.isArray()) {
            return List.of();
        }
        List<TraceLogEntry> out = new ArrayList<>(hits.size());
        for (JsonNode hit : hits) {
            JsonNode source = hit;
            if (hit.has("_source")) {
                source = hit.path("_source");
            }
            out.add(new TraceLogEntry(
                    source.path("_timestamp").asLong(0),
                    firstText(source, "severity", "severity_text", "severitytext", "level"),
                    firstText(source, "instrumentation_library_name", "logger_name", "log.logger", "logger"),
                    firstText(source, "thread_name", "log.thread.name", "thread"),
                    firstText(source, "body", "message"),
                    firstText(source, "trace_id", "traceid"),
                    firstText(source, "span_id", "spanid"),
                    firstNullable(source, "exception_type", "exception_type_name", "exceptionClass"),
                    firstNullable(source, "exception_stacktrace", "exception", "exception.message")
            ));
        }
        return out;
    }

    private List<TraceSpan> parseSpanHits(JsonNode root) {
        JsonNode hits = root.path("hits");
        if (!hits.isArray()) {
            return List.of();
        }
        List<TraceSpan> out = new ArrayList<>(hits.size());
        for (JsonNode hit : hits) {
            JsonNode source = hit;
            if (hit.has("_source")) {
                source = hit.path("_source");
            }
            long startUs = source.path("start_time").asLong(0);
            long endUs = source.path("end_time").asLong(0);
            long durationUs = source.path("duration").asLong(endUs - startUs);
            Map<String, Object> attributes = new LinkedHashMap<>();
            source.properties().forEach(entry -> {
                if (!KNOWN_SPAN_FIELDS.contains(entry.getKey())) {
                    attributes.put(entry.getKey(), objectMapper.convertValue(entry.getValue(), Object.class));
                }
            });
            out.add(new TraceSpan(
                    firstText(source, "span_id", "spanid"),
                    firstText(source, "trace_id", "traceid"),
                    firstText(source, "reference_parent_span_id", "parent_span_id", "parentspanid"),
                    firstText(source, "name", "operation_name"),
                    firstText(source, "service_name", "service"),
                    firstText(source, "operation_name", "name"),
                    startUs,
                    endUs,
                    durationUs,
                    firstText(source, "span_status", "status_code", "status"),
                    attributes
            ));
        }
        return out;
    }

    private List<Map<String, Object>> parseRawHits(JsonNode root) {
        JsonNode hits = root.path("hits");
        if (!hits.isArray()) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(hits.size());
        for (JsonNode hit : hits) {
            JsonNode source = hit;
            if (hit.has("_source")) {
                source = hit.path("_source");
            }
            out.add(objectMapper.convertValue(source, MAP_TYPE));
        }
        return out;
    }

    private long[] resolveWindowUs(long startMs, long endMs) {
        long effectiveEndMs = endMs;
        if (effectiveEndMs <= 0L) {
            effectiveEndMs = System.currentTimeMillis();
        }
        long effectiveStartMs = startMs;
        if (effectiveStartMs <= 0L) {
            int days = 7;
            if (properties != null && properties.getLookbackDays() > 0) {
                days = properties.getLookbackDays();
            }
            effectiveStartMs = effectiveEndMs - (long) days * 86_400_000L;
        }
        return new long[]{effectiveStartMs * 1000L, effectiveEndMs * 1000L};
    }

    private int clampLimit(int limit) {
        if (limit <= 0) {
            return 1;
        }
        if (limit > MAX_QUERY_LIMIT) {
            return MAX_QUERY_LIMIT;
        }
        return limit;
    }

    private String resolveLogStream() {
        if (properties != null && hasText(properties.getStream())) {
            return properties.getStream().trim();
        }
        return "springai_rag_logs";
    }

    private String resolveTraceStream() {
        if (properties != null && hasText(properties.getTraceStream())) {
            return properties.getTraceStream().trim();
        }
        return "default";
    }

    private String normalizedBaseUrl() {
        String url = properties.getUrl().trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private String sanitizeId(String traceId) {
        if (traceId == null) {
            return "";
        }
        return traceId.replaceAll("[^A-Za-z0-9-]", "");
    }

    private String sqlEscape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("'", "''");
    }

    private String firstText(JsonNode source, String... fields) {
        for (String field : fields) {
            JsonNode node = source.get(field);
            if (node != null && !node.isNull()) {
                String value;
                if (node.isObject() && node.has("stringValue")) {
                    value = node.path("stringValue").asText("");
                } else {
                    value = node.asText("");
                }
                if (!value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }

    private String firstNullable(JsonNode source, String... fields) {
        for (String field : fields) {
            JsonNode node = source.get(field);
            if (node != null && !node.isNull()) {
                String value = node.asText("");
                if (!value.isBlank()) {
                    return value;
                }
            }
        }
        return null;
    }

    private String basicAuth() {
        String user = properties.getUsername();
        if (user == null) {
            user = "";
        }
        String pass = properties.getPassword();
        if (pass == null) {
            pass = "";
        }
        String raw = user + ":" + pass;
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
