package com.jjx.customer.platform.knowledge.retrieval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jjx.customer.platform.cache.CacheMetrics;
import com.jjx.customer.platform.cache.CacheProperties;
import com.jjx.customer.platform.cache.DocumentVersionStamp;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 语义答案缓存 scope_key 隔离单测：
 * 验证 lookup 的 WHERE 包含 scope_key = ?、store 的 INSERT 写入 scope_key，且空/空白兜底 "all"。
 */
class SemanticAnswerCacheTest {

    private JdbcTemplate jdbcTemplate;
    private QueryEmbedder queryEmbedder;
    private DocumentVersionStamp docver;
    private CacheMetrics cacheMetrics;
    private SemanticAnswerCache semanticCache;

    @BeforeEach
    void setUp() throws Exception {
        jdbcTemplate = mock(JdbcTemplate.class);
        queryEmbedder = mock(QueryEmbedder.class);
        docver = mock(DocumentVersionStamp.class);
        cacheMetrics = mock(CacheMetrics.class);
        when(docver.current(anyString())).thenReturn(7L);
        when(queryEmbedder.embed(anyString())).thenReturn(new float[]{0.1f, 0.2f});
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        CacheProperties props = new CacheProperties();
        props.setEnabled(true);
        props.getSemantic().setEnabled(true);
        semanticCache = new SemanticAnswerCache(jdbcTemplate, queryEmbedder, props, docver, cacheMetrics);
    }

    @Test
    void lookup_WHERE带scopeKey且四参传入透传到SQL() {
        semanticCache.lookup("怎么冲红", "knowledge", "ph-1", "inc:abc123");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());

        String sql = sqlCaptor.getValue();
        Object[] args = argsCaptor.getValue();
        assertTrue(sql.contains("WHERE paradigm = ? AND docver = ? AND prompt_hash = ? AND scope_key = ?"));
        assertEquals("knowledge", args[1]);
        assertEquals(7L, args[2]);
        assertEquals("ph-1", args[3]);
        assertEquals("inc:abc123", args[4]);
    }

    @Test
    void lookup_三参重载与空白scopeKey兜底all() {
        semanticCache.lookup("怎么冲红", "knowledge", "ph-1");

        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).query(anyString(), any(RowMapper.class), argsCaptor.capture());
        assertEquals("all", argsCaptor.getValue()[4]);
    }

    @Test
    void store_INSERT写入scopeKey列且空白兜底all() {
        semanticCache.store("怎么冲红", "冲红步骤如下", "[]", "knowledge", "ph-1", 99L, "exc:deadbeef");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), argsCaptor.capture());

        String sql = sqlCaptor.getValue();
        Object[] args = argsCaptor.getValue();
        assertTrue(sql.contains("scope_key"));
        assertEquals("怎么冲红", args[0]);
        assertEquals("冲红步骤如下", args[2]);
        assertEquals("[]", args[3]);
        assertEquals("knowledge", args[4]);
        assertEquals(7L, args[5]);
        assertEquals("ph-1", args[6]);
        assertEquals("exc:deadbeef", args[7]);
        assertEquals(99L, args[8]);
    }

    @Test
    void store_六参重载默认写all() {
        semanticCache.store("怎么冲红", "冲红步骤如下", null, "knowledge", "ph-1", 100L);

        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).update(anyString(), argsCaptor.capture());
        assertEquals("all", argsCaptor.getValue()[7]);
    }
}
