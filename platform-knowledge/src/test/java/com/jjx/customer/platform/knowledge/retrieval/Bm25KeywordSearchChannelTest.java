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
import org.springframework.test.util.ReflectionTestUtils;

/**
 * BM25 关键词检索通道 AccessScope 过滤单测：
 * 验证 ALL / NONE / INCLUDE / EXCLUDE 的 SQL 谓词与参数绑定顺序。
 */
class Bm25KeywordSearchChannelTest {

    private JdbcTemplate jdbcTemplate;
    private Bm25KeywordSearchChannel channel;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(Object[].class), any(RowMapper.class)))
                .thenReturn(List.of());
        channel = new Bm25KeywordSearchChannel(jdbcTemplate, new ObjectMapper());
        ReflectionTestUtils.setField(channel, "available", true);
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
    void accessScope_all不追加docId过滤() {
        SearchContext ctx = SearchContext.builder()
                .query("冲红").topK(10).accessScope(AccessScope.all()).build();

        channel.search(ctx);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), paramsCaptor.capture(), any(RowMapper.class));

        String sql = sqlCaptor.getValue();
        Object[] params = paramsCaptor.getValue();
        assertFalse(sql.contains("metadata->>'doc_id'"));
        assertEquals(2, params.length);
        assertEquals("\"冲红\"", params[0]);
        assertEquals(10, params[1]);
    }

    @Test
    void accessScope_include追加IN谓词且参数顺序正确() {
        SearchContext ctx = SearchContext.builder()
                .query("冲红")
                .topK(6)
                .collectionId(9L)
                .restrictedDocIds(new LinkedHashSet<>(List.of("r-1")))
                .accessScope(AccessScope.include(List.of("doc-b", "doc-a")))
                .build();

        channel.search(ctx);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), paramsCaptor.capture(), any(RowMapper.class));

        String sql = sqlCaptor.getValue();
        Object[] params = paramsCaptor.getValue();
        assertTrue(sql.contains("WHERE content @@@ ? AND metadata->>'collection_id' = ? "
                + "AND metadata->>'doc_id' IN (?) AND metadata->>'doc_id' IN (?,?)"));
        assertEquals(6, params.length);
        assertEquals("\"冲红\"", params[0]);
        assertEquals("9", params[1]);
        assertEquals("r-1", params[2]);
        assertEquals("doc-a", params[3]);
        assertEquals("doc-b", params[4]);
        assertEquals(6, params[5]);
    }

    @Test
    void accessScope_exclude追加NOT_IN谓词且参数顺序正确() {
        SearchContext ctx = SearchContext.builder()
                .query("冲红")
                .topK(8)
                .accessScope(AccessScope.exclude(List.of("sec-2", "sec-1")))
                .build();

        channel.search(ctx);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), paramsCaptor.capture(), any(RowMapper.class));

        String sql = sqlCaptor.getValue();
        Object[] params = paramsCaptor.getValue();
        assertTrue(sql.contains("WHERE content @@@ ? AND metadata->>'doc_id' NOT IN (?,?)"));
        assertEquals(4, params.length);
        assertEquals("\"冲红\"", params[0]);
        assertEquals("sec-1", params[1]);
        assertEquals("sec-2", params[2]);
        assertEquals(8, params[3]);
    }
}
