package com.jjx.ai.llmobservability.backends.openobserve.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveProperties;
import com.jjx.ai.llmobservability.backends.openobserve.OpenObserveQueryClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenObserveMcpToolsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static class StubQueryClient extends OpenObserveQueryClient {

        final List<String> executedSqls = new ArrayList<>();
        final List<String> executedTypes = new ArrayList<>();
        final List<String> executedGets = new ArrayList<>();
        final Map<String, JsonNode> sqlByType = new LinkedHashMap<>();
        final Map<String, JsonNode> metricByStream = new LinkedHashMap<>();
        final Map<String, JsonNode> getByPath = new LinkedHashMap<>();

        StubQueryClient(OpenObserveProperties props) {
            super(props, MAPPER);
        }

        @Override
        protected JsonNode executeSql(String sql, String type, long startUs, long endUs) {
            executedSqls.add(sql);
            if (type == null) {
                executedTypes.add("logs");
            } else {
                executedTypes.add(type);
            }
            if ("metrics".equals(type)) {
                for (Map.Entry<String, JsonNode> entry : metricByStream.entrySet()) {
                    if (sql.contains("\"" + entry.getKey() + "\"")) {
                        return entry.getValue();
                    }
                }
                return null;
            }
            if ("traces".equals(type)) {
                return sqlByType.get("traces");
            }
            return sqlByType.get("logs");
        }

        @Override
        protected JsonNode executeGet(String relativePath) {
            executedGets.add(relativePath);
            return getByPath.get(relativePath);
        }
    }

    private static OpenObserveProperties enabledProps() {
        OpenObserveProperties props = new OpenObserveProperties();
        props.setUrl("http://localhost:5080/api/default");
        props.setStream("springai_rag_logs");
        props.setTraceStream("default");
        props.setQueryEnabled(true);
        props.setLookbackDays(7);
        return props;
    }

    private static JsonNode json(String raw) throws Exception {
        return MAPPER.readTree(raw);
    }

    @Test
    void queryLogsByTrace_正常串联返回且空traceId拦截() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("logs", json("""
                {
                  "hits": [
                    {
                      "_timestamp": 1733011200000000,
                      "severity": "ERROR",
                      "instrumentation_library_name": "com.jjx.OrderService",
                      "thread_name": "http-nio-8080-exec-1",
                      "body": "订单提交失败: 库存不足",
                      "trace_id": "trace-abc-1",
                      "span_id": "span-01"
                    },
                    {
                      "_timestamp": 1733011199000000,
                      "severity": "INFO",
                      "instrumentation_library_name": "com.jjx.OrderController",
                      "thread_name": "http-nio-8080-exec-1",
                      "body": "收到下单请求",
                      "trace_id": "trace-abc-1",
                      "span_id": "span-00"
                    }
                  ]
                }
                """));
        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);

        JsonNode empty = MAPPER.readTree(tools.queryLogsByTrace("   ", 20));
        assertFalse(empty.path("success").asBoolean());
        assertTrue(empty.path("error").asText().contains("traceId"));

        JsonNode result = MAPPER.readTree(tools.queryLogsByTrace("trace-abc-1", 20));
        assertTrue(result.path("success").asBoolean());
        assertEquals("trace-abc-1", result.path("traceId").asText());
        assertEquals(2, result.path("count").asInt());
        assertEquals("ERROR", result.path("logs").get(0).path("level").asText());
        assertEquals("com.jjx.OrderService", result.path("logs").get(0).path("logger").asText());
        assertEquals("订单提交失败: 库存不足", result.path("logs").get(0).path("message").asText());
        assertTrue(client.executedSqls.get(0).contains("trace_id='trace-abc-1'"));
    }

    @Test
    void searchLogs_按服务级别与关键字检索并转义单引号() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("logs", json("""
                {
                  "hits": [
                    {
                      "_timestamp": 1733011200000000,
                      "severity": "WARN",
                      "service_name": "customer-platform",
                      "instrumentation_library_name": "com.jjx.RagService",
                      "thread_name": "worker-1",
                      "trace_id": "t-99",
                      "span_id": "s-99",
                      "body": "检索超时 fallback"
                    }
                  ]
                }
                """));
        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);

        JsonNode result = MAPPER.readTree(tools.searchLogs(
                null, null, "customer-platform", "warn", "o'clock", 30));

        assertTrue(result.path("success").asBoolean());
        assertEquals(1, result.path("count").asInt());
        assertEquals("WARN", result.path("logs").get(0).path("level").asText());
        assertEquals("customer-platform", result.path("logs").get(0).path("serviceName").asText());
        String sql = client.executedSqls.get(0);
        assertTrue(sql.contains("service_name = 'customer-platform'"), sql);
        assertTrue(sql.contains("severity = 'WARN'"), sql);
        assertTrue(sql.contains("body LIKE '%o''clock%'"), sql);
        assertTrue(sql.contains("LIMIT 30"), sql);
    }

    @Test
    void topErrorPatterns_按logger与正文摘要聚合且按次数倒序() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("logs", json("""
                {
                  "hits": [
                    {
                      "_timestamp": 1733011201000000,
                      "severity": "ERROR",
                      "instrumentation_library_name": "com.jjx.DbRepo",
                      "trace_id": "t-1",
                      "body": "Connection pool exhausted\\n  waiting for connection"
                    },
                    {
                      "_timestamp": 1733011205000000,
                      "severity": "ERROR",
                      "instrumentation_library_name": "com.jjx.DbRepo",
                      "trace_id": "t-2",
                      "body": "Connection pool exhausted   waiting for connection"
                    },
                    {
                      "_timestamp": 1733011203000000,
                      "severity": "ERROR",
                      "instrumentation_library_name": "com.jjx.DbRepo",
                      "trace_id": "t-3",
                      "body": "Connection pool exhausted waiting for connection"
                    },
                    {
                      "_timestamp": 1733011206000000,
                      "severity": "ERROR",
                      "instrumentation_library_name": "com.jjx.LlmClient",
                      "trace_id": "t-4",
                      "body": "Upstream 502 Bad Gateway"
                    }
                  ]
                }
                """));
        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);

        JsonNode result = MAPPER.readTree(tools.topErrorPatterns("customer-platform", 60, 10));

        assertTrue(result.path("success").asBoolean());
        assertEquals(4, result.path("sampledErrors").asInt());
        assertEquals(2, result.path("count").asInt());

        JsonNode top1 = result.path("patterns").get(0);
        assertEquals("com.jjx.DbRepo", top1.path("logger").asText());
        assertEquals(3, top1.path("count").asInt());
        assertEquals("t-2", top1.path("sampleTraceId").asText());
        assertEquals("Connection pool exhausted waiting for connection", top1.path("pattern").asText());

        JsonNode top2 = result.path("patterns").get(1);
        assertEquals("com.jjx.LlmClient", top2.path("logger").asText());
        assertEquals(1, top2.path("count").asInt());
        assertEquals("t-4", top2.path("sampleTraceId").asText());
    }

    @Test
    void queryTraceSpans_兼容referenceParentSpanId并汇总错误与最慢Top5() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("traces", json("""
                {
                  "hits": [
                    {
                      "trace_id": "tr-1",
                      "span_id": "sp-root",
                      "reference_parent_span_id": "",
                      "service_name": "customer-platform",
                      "operation_name": "POST /api/chat",
                      "start_time": 1733011200000000,
                      "end_time": 1733011201500000,
                      "duration": 1500000,
                      "span_status": "OK"
                    },
                    {
                      "trace_id": "tr-1",
                      "span_id": "sp-sql",
                      "reference_parent_span_id": "sp-root",
                      "service_name": "customer-platform",
                      "operation_name": "SELECT kb_chunk",
                      "start_time": 1733011200100000,
                      "end_time": 1733011201000000,
                      "duration": 900000,
                      "span_status": "ERROR",
                      "status_code": "2",
                      "status_message": "query timeout",
                      "db_query_text": "SELECT * FROM kb_chunk WHERE doc_id = ?"
                    },
                    {
                      "trace_id": "tr-1",
                      "span_id": "sp-fast",
                      "reference_parent_span_id": "sp-root",
                      "service_name": "customer-platform",
                      "operation_name": "cache.get",
                      "start_time": 1733011200050000,
                      "end_time": 1733011200060000,
                      "duration": 10000,
                      "span_status": "OK"
                    }
                  ]
                }
                """));
        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);

        JsonNode result = MAPPER.readTree(tools.queryTraceSpans("tr-1", 100));

        assertTrue(result.path("success").asBoolean());
        assertEquals(3, result.path("totalSpans").asInt());
        assertEquals(1, result.path("errorSpans").asInt());
        assertEquals("sp-root", result.path("spans").get(1).path("parentSpanId").asText());
        assertEquals("query timeout", result.path("spans").get(1).path("statusMessage").asText());
        assertEquals("SELECT * FROM kb_chunk WHERE doc_id = ?",
                result.path("spans").get(1).path("dbQueryText").asText());

        JsonNode slowest = result.path("slowestSpans");
        assertEquals(3, slowest.size());
        assertEquals("POST /api/chat", slowest.get(0).path("operationName").asText());
        assertEquals(1500.0, slowest.get(0).path("durationMs").asDouble(), 0.01);
        assertEquals("SELECT kb_chunk", slowest.get(1).path("operationName").asText());
        assertEquals("SELECT * FROM kb_chunk WHERE doc_id = ?", slowest.get(1).path("dbQueryText").asText());
    }

    @Test
    void findSlowTraces_按阈值毫秒换算微秒查询并返回慢调用() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("traces", json("""
                {
                  "hits": [
                    {
                      "trace_id": "tr-slow-1",
                      "span_id": "sp-slow-1",
                      "service_name": "customer-platform",
                      "operation_name": "pgvector.search",
                      "duration": 1250500,
                      "span_status": "OK",
                      "db_query_text": "SELECT id FROM vector_store ORDER BY embedding <=> ?"
                    }
                  ]
                }
                """));
        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);

        JsonNode result = MAPPER.readTree(tools.findSlowTraces("customer-platform", 800L, 120, 15));

        assertTrue(result.path("success").asBoolean());
        assertEquals(800L, result.path("minDurationMs").asLong());
        assertEquals(1, result.path("count").asInt());
        JsonNode item = result.path("slowTraces").get(0);
        assertEquals("tr-slow-1", item.path("traceId").asText());
        assertEquals(1250.5, item.path("durationMs").asDouble(), 0.01);
        assertEquals("SELECT id FROM vector_store ORDER BY embedding <=> ?", item.path("dbQueryText").asText());

        String sql = client.executedSqls.get(0);
        assertTrue(sql.contains("service_name = 'customer-platform'"), sql);
        assertTrue(sql.contains("duration >= 800000"), sql);
        assertTrue(sql.contains("ORDER BY duration DESC LIMIT 15"), sql);
    }

    @Test
    void serviceHealthSummary_计算分位错误率并聚合JVM与CPU与HikariCP指标() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("traces", json("""
                {
                  "hits": [
                    {"duration": 100000, "span_status": "OK"},
                    {"duration": 200000, "span_status": "OK"},
                    {"duration": 500000, "span_status": "ERROR"},
                    {"duration": 1000000, "span_status": "OK"}
                  ]
                }
                """));
        client.sqlByType.put("logs", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011200000000, "severity": "ERROR", "body": "err1"},
                    {"_timestamp": 1733011201000000, "severity": "ERROR", "body": "err2"}
                  ]
                }
                """));
        // 按 _timestamp DESC 排列：每个 area+id 含重复旧样本，验证仅保留最新一条
        client.metricByStream.put("jvm_memory_used", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "heap", "id": "G1 Eden Space", "value": 104857600},
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "heap", "id": "G1 Old Gen", "value": 209715200},
                    {"_timestamp": 1733011201000000, "service_name": "customer-platform", "area": "heap", "id": "G1 Eden Space", "value": 52428800},
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "nonheap", "id": "Metaspace", "value": 67108864},
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "nonheap", "id": "CodeHeap", "value": 16777216},
                    {"_timestamp": 1733011201000000, "service_name": "customer-platform", "area": "nonheap", "id": "Metaspace", "value": 33554432}
                  ]
                }
                """));
        // G1 Eden/Survivor 上报 -1.0 必须忽略；nonheap 不计入 heapMaxMb；旧样本必须去重
        client.metricByStream.put("jvm_memory_max", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "heap", "id": "G1 Eden Space", "value": -1.0},
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "heap", "id": "G1 Survivor Space", "value": -1.0},
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "heap", "id": "G1 Old Gen", "value": 1073741824},
                    {"_timestamp": 1733011201000000, "service_name": "customer-platform", "area": "heap", "id": "G1 Old Gen", "value": 536870912},
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "area": "nonheap", "id": "Metaspace", "value": 268435456}
                  ]
                }
                """));
        client.metricByStream.put("process_cpu_usage", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "value": 0.2345},
                    {"_timestamp": 1733011200000000, "service_name": "customer-platform", "value": 0.88}
                  ]
                }
                """));
        client.metricByStream.put("hikaricp_connections", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "pool": "HikariPool-1", "value": 10}
                  ]
                }
                """));
        client.metricByStream.put("hikaricp_connections_active", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "pool": "HikariPool-1", "value": 3}
                  ]
                }
                """));
        client.metricByStream.put("hikaricp_connections_max", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "pool": "HikariPool-1", "value": 20}
                  ]
                }
                """));
        client.metricByStream.put("hikaricp_connections_pending", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "service_name": "customer-platform", "pool": "HikariPool-1", "value": 1}
                  ]
                }
                """));
        client.getByPath.put("/streams?type=logs", json("""
                {"list": [{"name": "springai_rag_logs", "stats": {"doc_num": 12345}}]}
                """));
        client.getByPath.put("/streams?type=traces", json("""
                {"list": [{"name": "default", "stats": {"doc_num": 6789}}]}
                """));

        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);
        JsonNode result = MAPPER.readTree(tools.serviceHealthSummary("customer-platform", 60));

        assertTrue(result.path("success").asBoolean());
        assertEquals(4, result.path("traces").path("sampleSpans").asInt());
        assertEquals(1, result.path("traces").path("errorSpans").asInt());
        assertEquals(0.25, result.path("traces").path("errorRate").asDouble(), 0.0001);
        assertEquals(200.0, result.path("traces").path("p50Ms").asDouble(), 0.01);
        assertEquals(1000.0, result.path("traces").path("p95Ms").asDouble(), 0.01);
        assertEquals(1000.0, result.path("traces").path("maxMs").asDouble(), 0.01);

        assertEquals(2, result.path("logs").path("sampledErrorLogs").asInt());

        JsonNode jvm = result.path("metrics").path("jvm");
        assertEquals(300.0, jvm.path("heapUsedMb").asDouble(), 0.01);
        assertEquals(1024.0, jvm.path("heapMaxMb").asDouble(), 0.01);
        assertEquals(29.3, jvm.path("heapUsagePercent").asDouble(), 0.01);
        assertEquals(80.0, jvm.path("nonHeapUsedMb").asDouble(), 0.01);
        assertEquals(100.0, jvm.path("heapPools").path("G1 Eden Space").asDouble(), 0.01);
        assertEquals(200.0, jvm.path("heapPools").path("G1 Old Gen").asDouble(), 0.01);
        assertEquals(2, jvm.path("heapPools").size());

        JsonNode cpu = result.path("metrics").path("cpu");
        assertEquals(23.45, cpu.path("processUsagePercent").asDouble(), 0.01);

        JsonNode hikari = result.path("metrics").path("hikari");
        assertEquals("HikariPool-1", hikari.path("pool").asText());
        assertEquals(3, hikari.path("active").asInt());
        assertEquals(10, hikari.path("total").asInt());
        assertEquals(20, hikari.path("max").asInt());
        assertEquals(1, hikari.path("pending").asInt());
        assertEquals(15.0, hikari.path("usagePercent").asDouble(), 0.01);

        assertEquals("springai_rag_logs", result.path("streams").path("logs").get(0).path("name").asText());
        assertEquals(12345L, result.path("streams").path("logs").get(0).path("docCount").asLong());
        assertEquals("default", result.path("streams").path("traces").get(0).path("name").asText());
        assertEquals(6789L, result.path("streams").path("traces").get(0).path("docCount").asLong());
        assertEquals("CRITICAL", result.path("status").asText());
        assertEquals(2, result.path("alerts").size());

        String traceSql = null;
        int metricSqlCount = 0;
        for (int i = 0; i < client.executedTypes.size(); i++) {
            String type = client.executedTypes.get(i);
            String sql = client.executedSqls.get(i);
            if ("traces".equals(type)) {
                traceSql = sql;
            } else if ("metrics".equals(type)) {
                metricSqlCount++;
                assertTrue(sql.contains("WHERE service_name = 'customer-platform'"),
                        "metrics SQL 应包含 service_name 过滤，实际 SQL: " + sql);
                assertTrue(sql.contains("ORDER BY _timestamp DESC"),
                        "metrics SQL 必须按 _timestamp DESC 排序，实际 SQL: " + sql);
            }
        }
        assertEquals(7, metricSqlCount);
        assertTrue(traceSql != null && traceSql.contains("ORDER BY _timestamp DESC"),
                "健康摘要 Span 采样必须按 _timestamp DESC 排序，实际 SQL: " + traceSql);
        assertFalse(traceSql.contains("ORDER BY duration DESC"),
                "健康摘要 Span 采样不得按 duration DESC 排序，实际 SQL: " + traceSql);
    }

    @Test
    void serviceHealthSummary_指标流缺失与缺省池名静默容错() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("traces", json("""
                {"hits": [{"duration": 150000, "span_status": "OK"}]}
                """));
        client.sqlByType.put("logs", json("""
                {"hits": []}
                """));
        // 仅提供缺 id 的 jvm_memory_used（走 default 池名）与负值 cpu，其余流全部缺失
        client.metricByStream.put("jvm_memory_used", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "area": "heap", "value": 52428800}
                  ]
                }
                """));
        client.metricByStream.put("process_cpu_usage", json("""
                {
                  "hits": [
                    {"_timestamp": 1733011205000000, "value": -1.0}
                  ]
                }
                """));

        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);
        JsonNode result = MAPPER.readTree(tools.serviceHealthSummary(null, 60));

        assertTrue(result.path("success").asBoolean());
        assertEquals("HEALTHY", result.path("status").asText());
        assertEquals(0, result.path("alerts").size());
        JsonNode jvm = result.path("metrics").path("jvm");
        assertEquals(50.0, jvm.path("heapUsedMb").asDouble(), 0.01);
        assertEquals(50.0, jvm.path("heapPools").path("default").asDouble(), 0.01);
        assertTrue(jvm.path("heapMaxMb").isMissingNode());
        assertTrue(jvm.path("heapUsagePercent").isMissingNode());
        assertTrue(jvm.path("nonHeapUsedMb").isMissingNode());
        assertTrue(result.path("metrics").path("cpu").isMissingNode());
        assertTrue(result.path("metrics").path("hikari").isMissingNode());

        for (int i = 0; i < client.executedTypes.size(); i++) {
            if ("metrics".equals(client.executedTypes.get(i))) {
                String sql = client.executedSqls.get(i);
                assertFalse(sql.contains("WHERE service_name"),
                        "serviceName 为空时 metrics SQL 不应拼接 WHERE service_name，实际 SQL: " + sql);
                assertTrue(sql.contains("ORDER BY _timestamp DESC"),
                        "metrics SQL 必须按 _timestamp DESC 排序，实际 SQL: " + sql);
            }
        }
    }

    @Test
    void serviceHealthSummary_告警阈值触发HEALTHY与DEGRADED与CRITICAL状态() throws Exception {
        // 1. DEGRADED：堆内存 82%、CPU 78%、Hikari 使用率 90%（pending=0）、P95=2500ms、错误率 5%、错误日志 12 条
        StubQueryClient warnClient = new StubQueryClient(enabledProps());
        StringBuilder warnSpans = new StringBuilder("{\"hits\": [");
        for (int i = 0; i < 20; i++) {
            if (i > 0) {
                warnSpans.append(',');
            }
            if (i == 0) {
                warnSpans.append("{\"duration\": 2500000, \"span_status\": \"ERROR\"}");
            } else if (i == 1) {
                warnSpans.append("{\"duration\": 2500000, \"span_status\": \"OK\"}");
            } else {
                warnSpans.append("{\"duration\": 500000, \"span_status\": \"OK\"}");
            }
        }
        warnSpans.append("]}");
        warnClient.sqlByType.put("traces", json(warnSpans.toString()));

        StringBuilder warnLogs = new StringBuilder("{\"hits\": [");
        for (int i = 0; i < 12; i++) {
            if (i > 0) {
                warnLogs.append(',');
            }
            warnLogs.append("{\"_timestamp\": 1733011200000000, \"severity\": \"ERROR\", \"body\": \"err\"}");
        }
        warnLogs.append("]}");
        warnClient.sqlByType.put("logs", json(warnLogs.toString()));

        warnClient.metricByStream.put("jvm_memory_used", json("""
                {"hits": [{"area": "heap", "id": "Old", "value": 859832320}]}
                """));
        warnClient.metricByStream.put("jvm_memory_max", json("""
                {"hits": [{"area": "heap", "id": "Old", "value": 1048576000}]}
                """));
        warnClient.metricByStream.put("process_cpu_usage", json("""
                {"hits": [{"value": 0.78}]}
                """));
        warnClient.metricByStream.put("hikaricp_connections_active", json("""
                {"hits": [{"pool": "HikariPool-1", "value": 18}]}
                """));
        warnClient.metricByStream.put("hikaricp_connections_max", json("""
                {"hits": [{"pool": "HikariPool-1", "value": 20}]}
                """));
        warnClient.metricByStream.put("hikaricp_connections_pending", json("""
                {"hits": [{"pool": "HikariPool-1", "value": 0}]}
                """));

        OpenObserveMcpTools warnTools = new OpenObserveMcpTools(warnClient, MAPPER);
        JsonNode warnResult = MAPPER.readTree(warnTools.serviceHealthSummary("customer-platform", 60));

        assertEquals("DEGRADED", warnResult.path("status").asText());
        assertEquals(6, warnResult.path("alerts").size());
        Set<String> warnMetrics = new LinkedHashSet<>();
        for (JsonNode alert : warnResult.path("alerts")) {
            assertEquals("WARN", alert.path("level").asText());
            warnMetrics.add(alert.path("metric").asText());
            assertFalse(alert.path("message").asText().isBlank());
        }
        assertEquals(Set.of(
                "jvm.heapUsagePercent",
                "cpu.processUsagePercent",
                "hikari.usagePercent",
                "traces.errorRate",
                "traces.p95Ms",
                "logs.sampledErrorLogs"), warnMetrics);

        // 2. CRITICAL：堆内存 95%、CPU 92%、Hikari pending=2、P95=6000ms、错误率 50%、错误日志 55 条
        StubQueryClient critClient = new StubQueryClient(enabledProps());
        critClient.sqlByType.put("traces", json("""
                {
                  "hits": [
                    {"duration": 6000000, "span_status": "ERROR"},
                    {"duration": 100000, "span_status": "OK"}
                  ]
                }
                """));
        StringBuilder critLogs = new StringBuilder("{\"hits\": [");
        for (int i = 0; i < 55; i++) {
            if (i > 0) {
                critLogs.append(',');
            }
            critLogs.append("{\"_timestamp\": 1733011200000000, \"severity\": \"ERROR\", \"body\": \"fatal\"}");
        }
        critLogs.append("]}");
        critClient.sqlByType.put("logs", json(critLogs.toString()));
        critClient.metricByStream.put("jvm_memory_used", json("""
                {"hits": [{"area": "heap", "id": "Old", "value": 996147200}]}
                """));
        critClient.metricByStream.put("jvm_memory_max", json("""
                {"hits": [{"area": "heap", "id": "Old", "value": 1048576000}]}
                """));
        critClient.metricByStream.put("process_cpu_usage", json("""
                {"hits": [{"value": 0.92}]}
                """));
        critClient.metricByStream.put("hikaricp_connections_pending", json("""
                {"hits": [{"pool": "HikariPool-1", "value": 2}]}
                """));

        OpenObserveMcpTools critTools = new OpenObserveMcpTools(critClient, MAPPER);
        JsonNode critResult = MAPPER.readTree(critTools.serviceHealthSummary("customer-platform", 60));

        assertEquals("CRITICAL", critResult.path("status").asText());
        assertEquals(6, critResult.path("alerts").size());
        for (JsonNode alert : critResult.path("alerts")) {
            assertEquals("CRITICAL", alert.path("level").asText());
        }
    }

    @Test
    void llmUsageSummary_多模型分组统计Token成本延迟与错误率并容错空数据() throws Exception {
        StubQueryClient client = new StubQueryClient(enabledProps());
        client.sqlByType.put("traces", json("""
                {
                  "hits": [
                    {
                      "operation_name": "chat deepseek-chat",
                      "gen_ai_request_model": "deepseek-chat",
                      "gen_ai_usage_input_tokens": 1000,
                      "gen_ai_usage_output_tokens": 200,
                      "gen_ai_usage_total_tokens": 1200,
                      "gen_ai_usage_cost": 0.001234,
                      "duration": 1500000,
                      "span_status": "OK"
                    },
                    {
                      "operation_name": "chat deepseek-chat",
                      "gen_ai_response_model": "deepseek-chat",
                      "gen_ai_usage_input_tokens": 500,
                      "gen_ai_usage_output_tokens": 100,
                      "gen_ai_usage_cost": 0.000500,
                      "duration": 2500000,
                      "span_status": "ERROR"
                    },
                    {
                      "operation_name": "chat deepseek-chat",
                      "gen_ai_request_model": "deepseek-chat",
                      "gen_ai_usage_input_tokens": 800,
                      "gen_ai_usage_output_tokens": 300,
                      "gen_ai_usage_total_tokens": 1100,
                      "gen_ai_usage_cost": 0.001000,
                      "duration": 2000000,
                      "span_status": "OK"
                    },
                    {
                      "operation_name": "embedding text-embedding-v3",
                      "gen_ai_request_model": "text-embedding-v3",
                      "gen_ai_usage_input_tokens": 400,
                      "gen_ai_usage_output_tokens": 0,
                      "gen_ai_usage_cost": 0.000080,
                      "duration": 300000,
                      "span_status": "OK"
                    },
                    {
                      "operation_name": "rag.rerank",
                      "duration": 450000,
                      "span_status": "OK"
                    }
                  ]
                }
                """));

        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);
        JsonNode result = MAPPER.readTree(tools.llmUsageSummary("customer-platform", 120, 100));

        assertTrue(result.path("success").asBoolean());
        assertEquals("customer-platform", result.path("serviceName").asText());
        assertEquals(120, result.path("windowMinutes").asInt());
        assertEquals(5, result.path("sampledCalls").asInt());
        assertEquals(2700L, result.path("totalInputTokens").asLong());
        assertEquals(600L, result.path("totalOutputTokens").asLong());
        assertEquals(3300L, result.path("totalTokens").asLong());
        assertEquals(0.002814, result.path("totalCost").asDouble(), 0.0000001);
        assertEquals(1, result.path("errorCalls").asInt());

        JsonNode models = result.path("models");
        assertEquals(3, models.size());
        JsonNode m0 = models.get(0);
        assertEquals("deepseek-chat", m0.path("model").asText());
        assertEquals(3, m0.path("calls").asInt());
        assertEquals(1, m0.path("errorCalls").asInt());
        assertEquals(0.3333, m0.path("errorRate").asDouble(), 0.0001);
        assertEquals(2300L, m0.path("inputTokens").asLong());
        assertEquals(600L, m0.path("outputTokens").asLong());
        assertEquals(2900L, m0.path("totalTokens").asLong());
        assertEquals(0.002734, m0.path("totalCost").asDouble(), 0.0000001);
        assertEquals(2000.0, m0.path("avgMs").asDouble(), 0.01);
        assertEquals(2000.0, m0.path("p50Ms").asDouble(), 0.01);
        assertEquals(2500.0, m0.path("p95Ms").asDouble(), 0.01);
        assertEquals(2500.0, m0.path("maxMs").asDouble(), 0.01);

        String sql = client.executedSqls.get(0);
        assertTrue(sql.contains("operation_name LIKE 'chat%'"), sql);
        assertTrue(sql.contains("operation_name LIKE 'embedding%'"), sql);
        assertTrue(sql.contains("operation_name LIKE 'rag.rerank%'"), sql);
        assertTrue(sql.contains("AND service_name = 'customer-platform'"), sql);
        assertTrue(sql.contains("ORDER BY _timestamp DESC LIMIT 100"), sql);

        // 空数据容错
        StubQueryClient emptyClient = new StubQueryClient(enabledProps());
        OpenObserveMcpTools emptyTools = new OpenObserveMcpTools(emptyClient, MAPPER);
        JsonNode emptyResult = MAPPER.readTree(emptyTools.llmUsageSummary(null, null, null));
        assertTrue(emptyResult.path("success").asBoolean());
        assertTrue(emptyResult.path("serviceName").isMissingNode());
        assertEquals(60, emptyResult.path("windowMinutes").asInt());
        assertEquals(0, emptyResult.path("sampledCalls").asInt());
        assertEquals(0L, emptyResult.path("totalTokens").asLong());
        assertEquals(0.0, emptyResult.path("totalCost").asDouble(), 0.000001);
        assertEquals(0, emptyResult.path("errorCalls").asInt());
        assertEquals(0, emptyResult.path("models").size());
    }

    @Test
    void queryDisabled时全部七个工具降级返回错误且MethodToolCallbackProvider注册七个工具() throws Exception {
        OpenObserveProperties disabled = enabledProps();
        disabled.setQueryEnabled(false);
        StubQueryClient client = new StubQueryClient(disabled);
        OpenObserveMcpTools tools = new OpenObserveMcpTools(client, MAPPER);

        assertFalse(MAPPER.readTree(tools.queryLogsByTrace("t1", 10)).path("success").asBoolean());
        assertFalse(MAPPER.readTree(tools.searchLogs(null, null, null, null, null, 10)).path("success").asBoolean());
        assertFalse(MAPPER.readTree(tools.topErrorPatterns(null, 60, 10)).path("success").asBoolean());
        assertFalse(MAPPER.readTree(tools.queryTraceSpans("t1", 10)).path("success").asBoolean());
        assertFalse(MAPPER.readTree(tools.findSlowTraces(null, 500L, 60, 10)).path("success").asBoolean());
        assertFalse(MAPPER.readTree(tools.serviceHealthSummary(null, 60)).path("success").asBoolean());
        assertFalse(MAPPER.readTree(tools.llmUsageSummary(null, 60, 100)).path("success").asBoolean());
        assertTrue(client.executedSqls.isEmpty(), "不可用时不应发起任何 SQL 查询");

        ToolCallbackProvider provider = MethodToolCallbackProvider.builder()
                .toolObjects(tools)
                .build();
        ToolCallback[] callbacks = provider.getToolCallbacks();
        assertEquals(7, callbacks.length);
        Set<String> names = new LinkedHashSet<>();
        for (ToolCallback callback : callbacks) {
            names.add(callback.getToolDefinition().name());
        }
        assertEquals(Set.of(
                "oo_query_logs_by_trace",
                "oo_search_logs",
                "oo_top_error_patterns",
                "oo_query_trace_spans",
                "oo_find_slow_traces",
                "oo_service_health_summary",
                "oo_llm_usage_summary"), names);
    }
}
