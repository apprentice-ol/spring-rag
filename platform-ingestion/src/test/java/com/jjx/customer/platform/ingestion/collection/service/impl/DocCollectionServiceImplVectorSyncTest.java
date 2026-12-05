package com.jjx.customer.platform.ingestion.collection.service.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.jjx.customer.platform.ingestion.acl.DocumentAccessService;
import com.jjx.customer.platform.ingestion.collection.domain.entity.DocCollectionEntity;
import com.jjx.customer.platform.ingestion.collection.mapper.DocCollectionMapper;
import com.jjx.customer.platform.ingestion.domain.entity.DocumentEntity;
import com.jjx.customer.platform.ingestion.mapper.DocumentMapper;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 归集同步向量 metadata 的 SQL 参数顺序回归（Mockito 全 mock，不碰数据库）：
 * 归集分支的 SQL 是「SET 里 to_jsonb(?) 占 collectionId，WHERE IN (?,?,...) 占 docIds」，
 * 此前参数列表 docIds 在前、collectionId 在后，绑定错位后永远匹配 0 行且不报错——
 * 真实库踩过（归集返回 200 但 metadata-&gt;&gt;'collection_id' 一直是空）。这里把两条分支
 * 传给 JdbcTemplate 的 SQL 文本与参数数组逐位钉死，防再次错位。
 */
class DocCollectionServiceImplVectorSyncTest {

    private static final long COLLECTION_ID = 12L;
    private static final String VECTOR_TABLE = "spring_ai_store_vector";

    private DocCollectionMapper collectionMapper;
    private DocumentMapper documentMapper;
    private DocumentAccessService documentAccessService;
    private JdbcTemplate jdbcTemplate;
    private DocCollectionServiceImpl service;

    @BeforeEach
    void setUp() {
        // 脱离 MyBatis 运行时 Lambda wrapper 需要实体的 TableInfo 缓存（幂等），同 DocumentAccessServiceTest 口径
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DocumentEntity.class);
        TableInfoHelper.initTableInfo(assistant, DocCollectionEntity.class);
        collectionMapper = mock(DocCollectionMapper.class);
        documentMapper = mock(DocumentMapper.class);
        documentAccessService = mock(DocumentAccessService.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        service = new DocCollectionServiceImpl(collectionMapper, documentMapper, documentAccessService, jdbcTemplate);
        ReflectionTestUtils.setField(service, "vectorTable", VECTOR_TABLE);
    }

    @Test
    void 归集进集合_参数先collectionId后docIds与占位符一致() {
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(collection(COLLECTION_ID));
        when(documentMapper.selectList(any())).thenReturn(List.of(doc("doc-1")));
        when(documentMapper.update(any(), any())).thenReturn(2);

        service.assign(COLLECTION_ID, List.of("doc-1", "doc-2"));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), argsCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("UPDATE " + VECTOR_TABLE));
        assertTrue(sql.contains("jsonb_set(metadata::jsonb"));
        assertTrue(sql.contains("::json"));
        // SET 里的 ? 先绑定 collectionId，IN (?,?,...) 依次绑定 docIds——第 0 位错成 docId 就是本 bug 的复发
        assertArrayEquals(new Object[]{String.valueOf(COLLECTION_ID), "doc-1", "doc-2"}, argsCaptor.getValue());
    }

    @Test
    void 移出集合_只删collection_id键参数仅docIds() {
        when(documentMapper.selectList(any())).thenReturn(List.of(doc("doc-1")));
        when(documentMapper.update(any(), any())).thenReturn(1);

        service.assign(null, List.of("doc-1", "doc-2"));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate).update(sqlCaptor.capture(), argsCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertFalse(sql.contains("jsonb_set"));
        assertTrue(sql.contains("metadata - 'collection_id'"));
        assertArrayEquals(new Object[]{"doc-1", "doc-2"}, argsCaptor.getValue());
    }

    private static DocCollectionEntity collection(long id) {
        DocCollectionEntity c = new DocCollectionEntity();
        c.setId(id);
        return c;
    }

    private static DocumentEntity doc(String docId) {
        DocumentEntity d = new DocumentEntity();
        d.setDocId(docId);
        return d;
    }
}
