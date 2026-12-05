package com.jjx.customer.platform.knowledge.retrieval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.document.AccessScope;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 向量检索通道单测（mock JdbcTemplate 捕获 ConnectionCallback 后用 mock Connection 回放）：
 * halfvec 表达式 SQL / 按"过滤后行数"选 exact / hnsw 执行策略 / count LIMIT 上界 /
 * 主查询异常时 finally 仍复位全部 GUC。
 */
class VectorSearchChannelTest {

    private static final int EF_SEARCH = 200;
    private static final int MAX_ROWS = 3000;

    /** 一次回放的环境：SQL 文本与 SET/RESET 语句都被记录，供逐条断言。 */
    private static final class Env {
        final List<String> executedSqls = new ArrayList<>();
        final List<String> preparedSqls = new ArrayList<>();
        final PreparedStatement countPs = mock(PreparedStatement.class);
        final PreparedStatement mainPs = mock(PreparedStatement.class);
    }

    /**
     * 搭一个能跑通 ConnectionCallback 的通道：SET/RESET 走 Statement 回放并记录；
     * count / 主查询按 SQL 文本分发给不同 PreparedStatement；行数由 matchedRows 决定。
     * mainQueryFails=true 时主查询 executeQuery 抛 SQLException（验证 finally 复位）。
     */
    private Env env;
    private VectorSearchChannel channel;

    private VectorSearchChannel buildChannel(int matchedRows, boolean mainQueryFails) throws Exception {
        Env e = new Env();
        this.env = e;

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Connection conn = mock(Connection.class);
        Statement st = mock(Statement.class);
        when(st.execute(anyString())).thenAnswer(inv -> {
            e.executedSqls.add(inv.getArgument(0));
            return true;
        });
        when(conn.createStatement()).thenReturn(st);

        ResultSet countRs = mock(ResultSet.class);
        when(countRs.next()).thenReturn(true, false);
        when(countRs.getInt(1)).thenReturn(matchedRows);
        when(e.countPs.executeQuery()).thenReturn(countRs);

        ResultSet mainRs = mock(ResultSet.class);
        when(mainRs.next()).thenReturn(true, false);
        when(mainRs.getString("content")).thenReturn("片段内容");
        when(mainRs.getDouble("similarity")).thenReturn(0.87);
        when(mainRs.getString("metadata")).thenReturn("{\"doc_id\":\"d-1\"}");
        if (mainQueryFails) {
            when(e.mainPs.executeQuery()).thenThrow(new SQLException("main query boom"));
        } else {
            when(e.mainPs.executeQuery()).thenReturn(mainRs);
        }

        when(conn.prepareStatement(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            e.preparedSqls.add(sql);
            if (sql.contains("count(*)")) {
                return e.countPs;
            }
            return e.mainPs;
        });

        when(jdbc.execute(any(ConnectionCallback.class))).thenAnswer(inv -> {
            ConnectionCallback<?> callback = inv.getArgument(0);
            return callback.doInConnection(conn);
        });

        QueryEmbedder embedder = mock(QueryEmbedder.class);
        when(embedder.embed(anyString())).thenReturn(new float[1024]);

        VectorSearchChannel c = new VectorSearchChannel(jdbc, new ObjectMapper(), embedder);
        ReflectionTestUtils.setField(c, "queryTimeoutSeconds", 30);
        ReflectionTestUtils.setField(c, "efSearch", EF_SEARCH);
        ReflectionTestUtils.setField(c, "exactKnnMaxRows", MAX_ROWS);
        return c;
    }

    private List<RetrievedChunk> search(SearchContext ctx) {
        return channel.search(ctx).getChunks();
    }

    @Test
    void 小范围过滤集走exact_统计上限3001_关索引扫描不设hnsw参数() throws Exception {
        channel = buildChannel(499, false);
        SearchContext ctx = SearchContext.builder().query("发票冲红")
                .collectionId(42L).threshold(0.0).build();

        List<RetrievedChunk> chunks = search(ctx);

        // count SQL：带 LIMIT，参数上界 = exactKnnMaxRows + 1（whereParams 1 个 + LIMIT 第 2 位）
        List<String> countSqls = env.preparedSqls.stream().filter(s -> s.contains("count(*)")).toList();
        assertEquals(1, countSqls.size(), "有过滤时恰好执行一次行数统计");
        assertTrue(countSqls.get(0).contains("LIMIT ?"));
        org.mockito.Mockito.verify(env.countPs).setObject(1, "42");
        org.mockito.Mockito.verify(env.countPs).setInt(2, MAX_ROWS + 1);

        // exact 路径：关 HNSW 索引扫描，不设任何 hnsw GUC
        assertTrue(env.executedSqls.contains("SET enable_indexscan = off"));
        assertFalse(env.executedSqls.contains("SET hnsw.ef_search = " + EF_SEARCH));
        assertFalse(env.executedSqls.contains("SET hnsw.iterative_scan = relaxed_order"));

        // 主查询走 halfvec 表达式（维度来自向量长度 1024），WHERE 写法与过滤索引表达式一致
        String mainSql = env.preparedSqls.stream().filter(s -> !s.contains("count(*)")).findFirst().orElseThrow();
        assertTrue(mainSql.contains("embedding::halfvec(1024) <=> ?::halfvec"));
        assertTrue(mainSql.contains("WHERE metadata->>'collection_id' = ?"));

        assertEquals(1, chunks.size());
        assertEquals("片段内容", chunks.get(0).getContent());
    }

    @Test
    void 大范围过滤集走hnsw_五个GUC齐发_不关indexscan() throws Exception {
        channel = buildChannel(20202, false);
        SearchContext ctx = SearchContext.builder().query("发票冲红")
                .collectionId(42L).threshold(0.0).build();

        List<RetrievedChunk> chunks = search(ctx);

        assertTrue(env.executedSqls.contains("SET hnsw.ef_search = " + EF_SEARCH));
        assertTrue(env.executedSqls.contains("SET hnsw.iterative_scan = relaxed_order"));
        assertTrue(env.executedSqls.contains("SET enable_seqscan = off"));
        assertTrue(env.executedSqls.contains("SET enable_bitmapscan = off"));
        assertTrue(env.executedSqls.contains("SET enable_sort = off"));
        assertFalse(env.executedSqls.contains("SET enable_indexscan = off"), "hnsw 路径不得关 indexscan（会逼出 b-tree+sort）");
        assertEquals(1, chunks.size());
    }

    @Test
    void 无过滤不执行count_直接走hnsw() throws Exception {
        channel = buildChannel(-1, false);
        SearchContext ctx = SearchContext.builder().query("发票冲红").threshold(0.0).build();

        List<RetrievedChunk> chunks = search(ctx);

        assertTrue(env.preparedSqls.stream().noneMatch(s -> s.contains("count(*)")),
                "不过滤时不做行数统计");
        assertTrue(env.executedSqls.contains("SET hnsw.ef_search = " + EF_SEARCH));
        assertFalse(env.executedSqls.contains("SET enable_indexscan = off"));
        assertEquals(1, chunks.size());
    }

    @Test
    void 主查询异常时finally仍复位全部GUC() throws Exception {
        channel = buildChannel(0, true);
        SearchContext ctx = SearchContext.builder().query("发票冲红").threshold(0.0).build();

        assertThrows(SQLException.class, () -> search(ctx));

        // 逐条断言：异常路径上 RESET 一个不少，GUC 不泄漏给归还池后的会话
        assertTrue(env.executedSqls.contains("RESET plan_cache_mode"));
        assertTrue(env.executedSqls.contains("RESET enable_seqscan"));
        assertTrue(env.executedSqls.contains("RESET enable_indexscan"));
        assertTrue(env.executedSqls.contains("RESET enable_bitmapscan"));
        assertTrue(env.executedSqls.contains("RESET enable_sort"));
        assertTrue(env.executedSqls.contains("RESET hnsw.ef_search"));
        assertTrue(env.executedSqls.contains("RESET hnsw.iterative_scan"));
    }

    @Test
    void accessScope_none与空include直接返回空不查库() throws Exception {
        channel = buildChannel(10, false);
        SearchContext noneCtx = SearchContext.builder().query("发票冲红").threshold(0.0)
                .accessScope(AccessScope.none()).build();
        assertTrue(search(noneCtx).isEmpty());
        assertTrue(env.preparedSqls.isEmpty(), "NONE 不应发任何 SQL");

        SearchContext emptyIncludeCtx = SearchContext.builder().query("发票冲红").threshold(0.0)
                .accessScope(AccessScope.include(List.of())).build();
        assertTrue(search(emptyIncludeCtx).isEmpty());
        assertTrue(env.preparedSqls.isEmpty(), "空 INCLUDE 不应发任何 SQL");
    }

    @Test
    void accessScope_all不追加docId过滤() throws Exception {
        channel = buildChannel(-1, false);
        SearchContext ctx = SearchContext.builder().query("发票冲红").threshold(0.0)
                .accessScope(AccessScope.all()).build();

        assertEquals(1, search(ctx).size());
        assertTrue(env.preparedSqls.stream().noneMatch(s -> s.contains("count(*)")));
        String mainSql = env.preparedSqls.get(0);
        assertFalse(mainSql.contains("metadata->>'doc_id'"));
    }

    @Test
    void accessScope_include追加IN谓词与顺序参数并走过滤统计() throws Exception {
        channel = buildChannel(100, false);
        SearchContext ctx = SearchContext.builder().query("发票冲红").topK(5).threshold(0.0)
                .collectionId(42L)
                .accessScope(AccessScope.include(List.of("doc-b", "doc-a")))
                .build();

        assertEquals(1, search(ctx).size());
        String countSql = env.preparedSqls.stream().filter(s -> s.contains("count(*)")).findFirst().orElseThrow();
        assertTrue(countSql.contains("metadata->>'collection_id' = ? AND metadata->>'doc_id' IN (?,?)"));
        org.mockito.Mockito.verify(env.countPs).setObject(1, "42");
        org.mockito.Mockito.verify(env.countPs).setObject(2, "doc-a");
        org.mockito.Mockito.verify(env.countPs).setObject(3, "doc-b");
        org.mockito.Mockito.verify(env.countPs).setInt(4, MAX_ROWS + 1);

        String mainSql = env.preparedSqls.stream().filter(s -> !s.contains("count(*)")).findFirst().orElseThrow();
        assertTrue(mainSql.contains("WHERE metadata->>'collection_id' = ? AND metadata->>'doc_id' IN (?,?)"));
        // 主查询参数顺序：1=vectorText, 2="42", 3="doc-a", 4="doc-b", 5=vectorText, 6=topK
        org.mockito.Mockito.verify(env.mainPs).setObject(2, "42");
        org.mockito.Mockito.verify(env.mainPs).setObject(3, "doc-a");
        org.mockito.Mockito.verify(env.mainPs).setObject(4, "doc-b");
        org.mockito.Mockito.verify(env.mainPs).setObject(6, 5);
    }

    @Test
    void accessScope_exclude追加NOT_IN谓词与顺序参数() throws Exception {
        channel = buildChannel(100, false);
        SearchContext ctx = SearchContext.builder().query("发票冲红").topK(8).threshold(0.0)
                .accessScope(AccessScope.exclude(List.of("secret-2", "secret-1")))
                .build();

        assertEquals(1, search(ctx).size());
        String countSql = env.preparedSqls.stream().filter(s -> s.contains("count(*)")).findFirst().orElseThrow();
        assertTrue(countSql.contains("metadata->>'doc_id' NOT IN (?,?)"));
        org.mockito.Mockito.verify(env.countPs).setObject(1, "secret-1");
        org.mockito.Mockito.verify(env.countPs).setObject(2, "secret-2");
        org.mockito.Mockito.verify(env.countPs).setInt(3, MAX_ROWS + 1);

        String mainSql = env.preparedSqls.stream().filter(s -> !s.contains("count(*)")).findFirst().orElseThrow();
        assertTrue(mainSql.contains("WHERE metadata->>'doc_id' NOT IN (?,?)"));
        org.mockito.Mockito.verify(env.mainPs).setObject(2, "secret-1");
        org.mockito.Mockito.verify(env.mainPs).setObject(3, "secret-2");
        org.mockito.Mockito.verify(env.mainPs).setObject(5, 8);
    }
}
