package com.jjx.customer.platform.knowledge.retrieval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.document.AccessScope;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * SQL 关键词检索通道 AccessScope 过滤单测：
 * 验证 ALL / NONE / INCLUDE / EXCLUDE 与 collectionId / restrictedDocIds 组合时的 SQL 谓词与 `?` 绑定顺序。
 */
class KeywordSearchChannelTest {

    private JdbcTemplate jdbcTemplate;
    private KeywordSearchChannel channel;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(Object[].class), any(RowMapper.class)))
                .thenReturn(List.of());
        channel = new KeywordSearchChannel(jdbcTemplate, new ObjectMapper());
    }

    private static int countPlaceholders(String sql) {
        int count = 0;
        for (int i = 0; i < sql.length(); i++) {
            if (sql.charAt(i) == '?') {
                count++;
            }
        }
        return count;
    }

    @Test
    void accessScope_none与空include直接返回空不查库() {
        SearchContext noneCtx = SearchContext.builder()
                .query("冲红").topK(10).accessScope(AccessScope.none()).build();
        assertTrue(channel.search(noneCtx).getChunks().isEmpty());

        SearchContext emptyIncludeCtx = SearchContext.builder()
                .query("冲红").topK(10).accessScope(AccessScope.include(List.of())).build();
        assertTrue(channel.search(emptyIncludeCtx).getChunks().isEmpty());

        verify(jdbcTemplate, never()).query(anyString(), any(Object[].class), any(RowMapper.class));
    }

    @Test
    void accessScope_all不追加docId过滤且占位符与参数一一对齐() {
        SearchContext ctx = SearchContext.builder()
                .query("冲红").topK(10).accessScope(AccessScope.all()).build();

        channel.search(ctx);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), paramsCaptor.capture(), any(RowMapper.class));

        String sql = sqlCaptor.getValue();
        Object[] params = paramsCaptor.getValue();
        assertFalse(sql.contains("metadata->>'doc_id'"));
        assertEquals(countPlaceholders(sql), params.length);
        assertEquals(10, params[params.length - 1]);
    }

    @Test
    void accessScope_include组合collection与restrictedDocIds时占位符与绑定顺序严格对齐() {
        // 单整词 "冲红"：SELECT 3 个 ?，WHERE filters (1 + 1 + 2 = 4 个 ?)，WHERE groups 3 个 ?，LIMIT 1 个 ?
        SearchContext ctx = SearchContext.builder()
                .query("冲红")
                .topK(7)
                .collectionId(42L)
                .restrictedDocIds(new LinkedHashSet<>(List.of("r-1")))
                .accessScope(AccessScope.include(List.of("doc-b", "doc-a")))
                .build();

        channel.search(ctx);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), paramsCaptor.capture(), any(RowMapper.class));

        String sql = sqlCaptor.getValue();
        Object[] params = paramsCaptor.getValue();
        assertTrue(sql.contains("WHERE metadata->>'collection_id' = ? AND metadata->>'doc_id' IN (?) "
                + "AND metadata->>'doc_id' IN (?,?) AND ("));
        assertEquals(countPlaceholders(sql), params.length);
        // 0..2: SELECT 整词 3 个占位符
        assertEquals("冲红", params[0]);
        assertEquals("冲红", params[1]);
        assertEquals("冲红", params[2]);
        // 3..6: WHERE filters（collectionId, restrictedDocIds, accessScope.docIds 字典序）
        assertEquals("42", params[3]);
        assertEquals("r-1", params[4]);
        assertEquals("doc-a", params[5]);
        assertEquals("doc-b", params[6]);
        // 7..9: WHERE groups 整词 3 个占位符
        assertEquals("冲红", params[7]);
        assertEquals("冲红", params[8]);
        assertEquals("冲红", params[9]);
        // 10: LIMIT
        assertEquals(7, params[10]);
    }

    @Test
    void accessScope_exclude追加NOT_IN谓词且参数落在WHERE过滤位() {
        SearchContext ctx = SearchContext.builder()
                .query("冲红")
                .topK(5)
                .accessScope(AccessScope.exclude(List.of("sec-2", "sec-1")))
                .build();

        channel.search(ctx);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), paramsCaptor.capture(), any(RowMapper.class));

        String sql = sqlCaptor.getValue();
        Object[] params = paramsCaptor.getValue();
        assertTrue(sql.contains("WHERE metadata->>'doc_id' NOT IN (?,?) AND ("));
        assertEquals(countPlaceholders(sql), params.length);
        assertEquals("冲红", params[0]);
        assertEquals("冲红", params[1]);
        assertEquals("冲红", params[2]);
        assertEquals("sec-1", params[3]);
        assertEquals("sec-2", params[4]);
        assertEquals("冲红", params[5]);
        assertEquals("冲红", params[6]);
        assertEquals("冲红", params[7]);
        assertEquals(5, params[8]);
    }
}
