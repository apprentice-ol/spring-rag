package com.jjx.customer.platform.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.StatementType;
import net.ttddyy.observation.tracing.QueryContext;
import net.ttddyy.observation.tracing.opentelemetry.OpenTelemetryAttributesManager;
import net.ttddyy.observation.tracing.opentelemetry.OpenTelemetryConnectionUrlParser;
import net.ttddyy.observation.tracing.opentelemetry.OpenTelemetryQueryObservationConvention;
import net.ttddyy.observation.tracing.opentelemetry.SimpleDatabaseNamespaceRetriever;
import net.ttddyy.observation.tracing.opentelemetry.SimpleOpenTelemetryConnectionUrlParser;
import net.ttddyy.observation.tracing.opentelemetry.jsqlparser.JSqlParserQueryAnalyzer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * JDBC 观测回归：哪类 SQL observation 不该产生 span，以及解析不了的语句 span 叫什么名字。
 *
 * <p>要滤掉的两类：向量检索前后的 {@code SET} / {@code RESET} 会话控制语句（一条对话 trace 固定多出十来个，
 * 夹在 rag.channel.vector 下面，2026-12-05 用户反馈 trace 瀑布太乱）；没有 trace 上下文的 SQL
 * （启动期建表校验等，2026-10-12 实测 532 条独立迷你 trace 刷屏）。业务 SQL 与「一批里混着业务 SQL」的
 * 批次必须照常产生 span。</p>
 *
 * <p>命名约定用真实的 JSqlParser 分析器跑：BM25 的 {@code content @@@ ?} 语法它解析不了，库名
 * {@code springai_rag} 会直接成为 span 名，在瀑布 / DAG 里看不出在做什么。</p>
 */
class JdbcObservationConfigTest {

    private static final String QUERY_OBSERVATION = "jdbc.datasource.query";

    private static final String BM25_SQL = "SELECT content, metadata, pdb.score(content) AS bm25_score "
            + "FROM spring_ai_store_vector WHERE content @@@ ? ORDER BY pdb.score(content) DESC LIMIT ?";

    private final Tracer tracer = Mockito.mock(Tracer.class);
    private final Span currentSpan = Mockito.mock(Span.class);
    private final ObservationPredicate predicate = new JdbcObservationConfig().jdbcObservationPredicate(tracer);

    private final OpenTelemetryAttributesManager attributesManager = attributesManager();
    private final JdbcObservationConfig.FallbackNamedQueryObservationConvention convention =
            new JdbcObservationConfig.FallbackNamedQueryObservationConvention(attributesManager);

    private void withTraceContext(boolean present) {
        Mockito.when(tracer.currentSpan()).thenReturn(present ? currentSpan : null);
    }

    @Test
    void SET和RESET会话控制语句不产生span() {
        withTraceContext(true);
        assertFalse(predicate.test(QUERY_OBSERVATION, queryContext("SET hnsw.ef_search = 200")));
        assertFalse(predicate.test(QUERY_OBSERVATION, queryContext("RESET hnsw.ef_search")));
        // 大小写与前置空白不影响判定
        assertFalse(predicate.test(QUERY_OBSERVATION, queryContext("  reset hnsw.iterative_scan")));
        assertFalse(predicate.test(QUERY_OBSERVATION, queryContext("SET a = 1", "RESET b")));
    }

    @Test
    void 业务SQL有trace上下文时照常产生() {
        withTraceContext(true);

        assertTrue(predicate.test(QUERY_OBSERVATION, queryContext("SELECT 1")));
        assertTrue(predicate.test(QUERY_OBSERVATION, queryContext("select 1")));
    }

    @Test
    void 业务SQL没有trace上下文时不产生() {
        withTraceContext(false);

        assertFalse(predicate.test(QUERY_OBSERVATION, queryContext("SELECT 1")));
    }

    @Test
    void 一批里混着业务SQL时整批照常产生() {
        withTraceContext(true);

        assertTrue(predicate.test(QUERY_OBSERVATION, queryContext("SET a = 1", "SELECT 1")));
    }

    @Test
    void 没有语句文本的context按有无trace上下文判定() {
        withTraceContext(true);
        assertTrue(predicate.test(QUERY_OBSERVATION, queryContext()), "空的语句列表不得抛异常");

        withTraceContext(false);
        assertFalse(predicate.test(QUERY_OBSERVATION, new QueryContext()), "queries 尚未填充时同无上下文处理");
    }

    @Test
    void 非jdbc观测一律保留() {
        withTraceContext(false);

        assertTrue(predicate.test("http post", new QueryContext()));
        assertTrue(predicate.test("rag.retrieve", new QueryContext()));
    }

    // ---------- 解析不了时 span 名的兜底 ----------

    @Test
    void BM25语句解析不了时名字补成命令加表名() {
        // 库的默认约定：属性里没有命令和表，名字一路回退到库名
        OpenTelemetryQueryObservationConvention libraryDefault =
                new OpenTelemetryQueryObservationConvention(attributesManager);
        assertEquals("springai_rag", libraryDefault.getContextualName(observedQuery(BM25_SQL)));

        assertEquals("SELECT spring_ai_store_vector", convention.getContextualName(observedQuery(BM25_SQL)));
    }

    @Test
    void 解析得了的语句沿用库的名字() {
        String sql = "SELECT id FROM sa_message WHERE conversation_id = ? ORDER BY created_at";

        assertEquals("SELECT sa_message", convention.getContextualName(observedQuery(sql)));
    }

    @Test
    void 解析不了又取不到表名时沿用库名() {
        // 不以 SQL 命令开头：无从猜起
        assertEquals("springai_rag", convention.getContextualName(observedQuery("content @@@ ?")));
        // 一批多条：不猜是哪条，沿用库名
        assertEquals("springai_rag", convention.getContextualName(observedQuery(BM25_SQL, "content @@@ ?")));
    }

    private static QueryContext queryContext(String... sql) {
        QueryContext context = new QueryContext();
        List<String> queries = Arrays.asList(sql);
        context.setQueries(queries);
        return context;
    }

    /** 库在取名字前已把语句和执行信息填进 context（QueryInfo 给分析器，ExecutionInfo 说明是不是预编译语句）。 */
    private static QueryContext observedQuery(String... sql) {
        QueryContext context = queryContext(sql);
        context.setUrl("jdbc:postgresql://localhost:5432/springai_rag");
        ExecutionInfo executionInfo = new ExecutionInfo();
        executionInfo.setStatementType(StatementType.PREPARED);
        context.setExecutionInfo(executionInfo);
        List<QueryInfo> queryInfos = new ArrayList<>();
        for (String statement : sql) {
            queryInfos.add(new QueryInfo(statement));
        }
        context.setQueryInfoList(queryInfos);
        return context;
    }

    /** 与自动配置同样的搭配：真实的 JSqlParser 分析器 + 库自带的连接串解析器（库名取自连接串末段）。 */
    private static OpenTelemetryAttributesManager attributesManager() {
        SimpleDatabaseNamespaceRetriever retriever = new SimpleDatabaseNamespaceRetriever();
        OpenTelemetryConnectionUrlParser urlParser =
                new SimpleOpenTelemetryConnectionUrlParser(Map.of("postgresql", retriever));
        return new OpenTelemetryAttributesManager(urlParser, new JSqlParserQueryAnalyzer());
    }
}
