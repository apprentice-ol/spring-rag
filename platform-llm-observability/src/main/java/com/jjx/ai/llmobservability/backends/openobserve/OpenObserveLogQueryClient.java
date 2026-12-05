package com.jjx.ai.llmobservability.backends.openobserve;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OpenObserve 日志查询客户端（数据面）：{@code POST /api/{org}/_search}，
 * Basic auth，SQL-only（DataFusion），时间戳为 epoch 微秒。
 *
 * <p>两条查询路径：traceId 精查（字段名来自 {@link OpenObserveEndpoint#traceIdField()}，
 * 回溯 lookbackDays）与时间窗模糊查（SQL LIMIT 与 body size 同值，钳制 [1,200]）。
 * hits 是扁平记录对象（无 _source 包装），逐条整体转 Map。失败语义：
 * HTTP 非 2xx / OO 拒收（200+code）/ 超时 / 异常一律转 {@link QueryResult#failed}（带原因）
 * 并 warn，绝不向调用方抛——但<b>失败与"成功空结果"在类型上必须可区分</b>，
 * 由调用方决定缓存与回喂策略（失败不可入缓存、不可伪装成"没查到"）。</p>
 *
 * <p>不做 Spring bean：端点配置由调用方实现 {@link OpenObserveEndpoint} 自带
 * （不同消费方配置源不同），构造后自行持有。</p>
 */
public class OpenObserveLogQueryClient {

    private static final Logger log = LoggerFactory.getLogger(OpenObserveLogQueryClient.class);

    /** 时间窗模糊查的 limit 硬上限。 */
    public static final int MAX_WINDOW_LIMIT = 200;

    /**
     * 查询结果：成功（含空）与失败在类型上分开。
     *
     * <p>为什么不是"失败返回空列表"：空列表既是合法结果（真没查到）又是失败信号，
     * 调用方只能二选一——2026-10-14 服务器实证了代价：精查 SQL 字段被 OO 400 拒收 →
     * 空列表 → 被 24h 缓存固化成"永远查不到"，而卡片显示"未命中"（其实从未查成）。
     * 失败带原因上浮后，缓存与用户话术都能各就各位。</p>
     */
    public record QueryResult(List<Map<String, Object>> logs, String failure) {

        /** @return 成功结果（logs 可为空——"查到了但没有"是合法结果） */
        public static QueryResult ok(List<Map<String, Object>> logs) {
            if (logs == null) {
                return new QueryResult(List.of(), null);
            }
            return new QueryResult(logs, null);
        }

        /** @return 失败结果（failure 为可读原因，回喂模型/卡片的原文） */
        public static QueryResult failed(String reason) {
            String effectiveReason;
            if (reason == null || reason.isBlank()) {
                effectiveReason = "未知原因";
            } else {
                effectiveReason = reason;
            }
            return new QueryResult(List.of(), effectiveReason);
        }

        /** @return true = 查询实际执行且被服务端接受（空结果也算成功） */
        public boolean isOk() {
            return failure == null;
        }
    }

    private final OpenObserveEndpoint props;

    private final HttpClient http;

    private final ObjectMapper objectMapper;

    /**
     * @param props        OpenObserve 端点配置（调用方配置源）
     * @param objectMapper JSON 解析
     */
    public OpenObserveLogQueryClient(OpenObserveEndpoint props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    /** @return 是否可用（已配置 url + 账号 + 启用开关） */
    public boolean isAvailable() {
        return unavailableReason() == null;
    }

    /**
     * @return 不可用原因（可用时为 null）。把"未配置"拆成具体缺哪一项，
     *         否则排查时只看到一句笼统的"未配置"，无从下手。
     */
    public String unavailableReason() {
        if (props == null) {
            return "ops.openobserve 整段配置缺失";
        }
        if (!props.queryEnabled()) {
            return "ops.openobserve.query-enabled=false";
        }
        if (props.url() == null || props.url().isBlank()) {
            return "ops.openobserve.url 为空";
        }
        if (props.username() == null || props.username().isBlank()) {
            return "ops.openobserve.username 为空（检查 .env 的 OO_USERNAME 是否被读到）";
        }
        return null;
    }

    /**
     * traceId 精查：全链路日志按时间倒序。
     *
     * @param traceId 链路 id
     * @param limit   返回条数
     * @return 查询结果（失败带原因）
     */
    public QueryResult searchLogsByTraceId(String traceId, int limit) {
        String sql = traceSql(streamOf(), props.traceIdField(), traceId, serviceExclusion(), limit);
        long endMs = System.currentTimeMillis();
        long endMicros = endMs * 1000L;
        long startMicros = endMicros - props.lookbackDays() * 86_400_000_000L;
        // 精查时间窗是回溯窗口（lookbackDays），limit 写在 SQL 里，body 不带 from/size
        String body = "{\"query\":{\"sql\":" + jsonQuote(sql)
                + ",\"start_time\":" + startMicros + ",\"end_time\":" + endMicros + "}}";
        return search(body);
    }

    /**
     * traceId 精查 SQL（可单测的纯函数）。
     *
     * <p><b>字段名必须来自配置（单一精确来源）</b>：OO 对 SQL 里的未知字段强校验，
     * 拼上"候选字段"看似兼容、实为炸弹——只要流 schema 里没有其中任一候选，
     * 整条查询 400（2026-10-14 服务器实证）。宽容兜底只允许留在读取侧。</p>
     *
     * @param stream       流名
     * @param traceIdField traceId 列名（空白回落 trace_id）
     * @param traceId      链路 id（单引号转义）
     * @param exclusion    服务排除谓词（空 = 不加）
     * @param limit        返回条数
     * @return SQL
     */
    static String traceSql(String stream, String traceIdField, String traceId, String exclusion, int limit) {
        String field;
        if (traceIdField == null || traceIdField.isBlank()) {
            field = "trace_id";
        } else {
            field = traceIdField;
        }
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT * FROM \"").append(stream).append("\" WHERE ")
                .append(field).append("='").append(sqlEscape(traceId)).append('\'');
        if (exclusion != null && !exclusion.isEmpty()) {
            sql.append(" AND ").append(exclusion);
        }
        sql.append(" ORDER BY _timestamp DESC LIMIT ").append(Math.max(1, limit));
        return sql.toString();
    }

    /**
     * 时间窗模糊查。
     *
     * @param startMs  开始时间（epoch 毫秒）
     * @param endMs    结束时间（epoch 毫秒）
     * @param whereSql 可选 WHERE 子句（不含 WHERE 关键字）
     * @param limit    返回条数（钳制 [1,200]，SQL LIMIT 与 body size 同值）
     * @return 查询结果（失败带原因）
     */
    public QueryResult searchLogs(long startMs, long endMs, String whereSql, int limit) {
        int effective = Math.max(1, Math.min(limit, MAX_WINDOW_LIMIT));
        String where = "";
        if (whereSql != null && !whereSql.isBlank()) {
            where = " WHERE " + whereSql;
        }
        String exclusion = serviceExclusion();
        if (!exclusion.isEmpty()) {
            // 调用方没给 WHERE 时排除谓词要自己起一个，否则 "FROM t AND ..." 是非法 SQL
            if (where.isEmpty()) {
                where = " WHERE " + exclusion;
            } else {
                where = where + " AND " + exclusion;
            }
        }
        String sql = "SELECT * FROM \"" + streamOf() + "\"" + where
                + " ORDER BY _timestamp DESC LIMIT " + effective;
        // 0/负值端点不能透传：OO 对无效时间范围直接 400 拒收，客户端吞掉后静默变"无命中"
        long[] window = normalizeWindow(startMs, endMs, System.currentTimeMillis(), props.lookbackDays());
        String body = "{\"query\":{\"sql\":" + jsonQuote(sql)
                + ",\"start_time\":" + window[0] * 1000L
                + ",\"end_time\":" + window[1] * 1000L
                + ",\"size\":" + effective + ",\"from\":0}}";
        return search(body);
    }

    /**
     * 时间窗兜底（可单测的纯函数）：无效端点替换为回溯窗，绝不把 0 发给服务端。
     *
     * <p><b>为什么值得钉</b>：调用方约定"start/end 均缺省 = 不限时间全量按关键字查"
     * （见 QueryLogsTool 的工具描述与 LogBackfill 的去窗重试），但 OO 的 {@code _search}
     * 要求 start_time/end_time 是有效 epoch 微秒——{@code 0} 会得到
     * {@code 400 [file_list] invalid time range}，客户端按失败语义返回空列表，
     * 整条"不限时间查"路径从上线起就静默全空（2026-09-20 OO 里 13 条 400 实证）。
     * 兜底窗复用 traceId 精查的 lookbackDays 语义：语义上"全量"就是"回溯这么长"。</p>
     *
     * @param startMs      开始时间（epoch 毫秒，<=0 视为缺省）
     * @param endMs        结束时间（epoch 毫秒，<=0 视为缺省）
     * @param nowMs        当前时刻（注入以便测试）
     * @param lookbackDays 缺省端点的回溯天数（<=0 按 1 天）
     * @return {@code [startMs, endMs]}，两端正的 epoch 毫秒
     */
    static long[] normalizeWindow(long startMs, long endMs, long nowMs, int lookbackDays) {
        long end;
        if (endMs > 0) {
            end = endMs;
        } else {
            end = nowMs;
        }
        long backoff = Math.max(1, lookbackDays) * 86_400_000L;
        long start;
        if (startMs > 0) {
            start = startMs;
        } else {
            start = end - backoff;
        }
        return new long[]{start, end};
    }

    /**
     * 服务排除谓词（空 = 不加）。
     *
     * <p>把平台自身的日志挡在查询之外——读回来会自我循环，见
     * {@link OpenObserveEndpoint#excludeServices()}。两条查询路径都得挂：
     * 报文/响应这类高影响槽是从 traceId 精查里挖出来的，漏挂一条等于没修。</p>
     */
    private String serviceExclusion() {
        return serviceExclusion(props.serviceField(), props.excludeServices());
    }

    /** 可单测的纯函数：拼 {@code field != 'a' AND field != 'b'}；无排除项返回空串。 */
    static String serviceExclusion(String field, String rawServices) {
        if (rawServices == null || rawServices.isBlank()) {
            return "";
        }
        String column;
        if (field == null || field.isBlank()) {
            column = "service_name";
        } else {
            column = field;
        }
        return Arrays.stream(rawServices.split(","))
                .map(String::trim)
                .filter(name -> !name.isBlank())
                .map(name -> column + " != '" + sqlEscape(name) + "'")
                .collect(Collectors.joining(" AND "));
    }

    /**
     * 发起 _search 请求并解析 hits。
     *
     * @param body 请求体 JSON
     * @return 查询结果；失败带可读原因（回喂模型/卡片的原文）
     */
    private QueryResult search(String body) {
        if (!isAvailable()) {
            log.warn("[openobserve] 跳过查询（不可用）：{}", unavailableReason());
            return QueryResult.failed("查询服务不可用：" + unavailableReason());
        }
        // 请求体落日志：空结果时能对着实际发出的 SQL/窗口归因——
        // 2026-09-21 真机排查"同条件手工命中、应用 0 命中"，此处无日志导致只能逐层猜测
        log.info("[openobserve] 查询请求: {}", preview(body));
        try {
            String searchUrl = props.url();
            if (searchUrl.endsWith("/")) {
                searchUrl = searchUrl + "_search";
            } else {
                searchUrl = searchUrl + "/_search";
            }
            int timeoutSeconds;
            if (props.timeoutSeconds() <= 0) {
                timeoutSeconds = 10;
            } else {
                timeoutSeconds = props.timeoutSeconds();
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(searchUrl))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", basicAuth())
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("[openobserve] 查询失败 status={} body={}", response.statusCode(),
                        preview(response.body()));
                return QueryResult.failed("HTTP " + response.statusCode() + "：" + preview(response.body()));
            }
            JsonNode root = objectMapper.readTree(response.body());
            // OpenObserve 的查询错误（列不存在、SQL 语法错等）返回 200 + {code,message}，
            // 不检查会静默变成"无命中"——排查时最误导人的失败模式，必须显式记录。
            JsonNode code = root.path("code");
            if (code.isNumber() && code.asInt() != 0) {
                log.warn("[openobserve] 查询被拒 code={} message={}", code.asInt(),
                        preview(root.path("message").asText()));
                return QueryResult.failed("查询被拒 code=" + code.asInt() + "：" + root.path("message").asText());
            }
            JsonNode hits = root.path("hits");
            List<Map<String, Object>> out = new ArrayList<>();
            if (hits.isArray()) {
                for (JsonNode hit : hits) {
                    out.add(objectMapper.convertValue(hit, LinkedHashMap.class));
                }
            }
            return QueryResult.ok(out);
        } catch (IOException e) {
            log.warn("[openobserve] 查询异常：{}", e.getMessage());
            return QueryResult.failed("请求异常：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return QueryResult.failed("请求被中断");
        }
    }

    private String streamOf() {
        if (props.stream() == null || props.stream().isBlank()) {
            return "default";
        }
        return props.stream();
    }

    private String basicAuth() {
        String password = props.password();
        if (password == null) {
            password = "";
        }
        String credentials = props.username() + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    /** SQL 单引号转义（单引号翻倍）。 */
    public static String sqlEscape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("'", "''");
    }

    private String jsonQuote(String value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
    }

    private String preview(String body) {
        if (body == null) {
            return "";
        }
        if (body.length() > 300) {
            return body.substring(0, 300) + "…";
        }
        return body;
    }
}
