package com.jjx.customer.platform.ingestion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.cache.DocumentVersionStamp;
import com.jjx.customer.platform.ingestion.acl.DocumentAccessService;
import com.jjx.customer.platform.ingestion.collection.domain.entity.DocCollectionEntity;
import com.jjx.customer.platform.ingestion.collection.mapper.DocCollectionMapper;
import com.jjx.customer.platform.ingestion.domain.entity.DocumentEntity;
import com.jjx.customer.platform.ingestion.engine.IngestionContext;
import com.jjx.customer.platform.ingestion.engine.IngestionEngine;
import com.jjx.customer.platform.ingestion.engine.PipelineDefinition;
import com.jjx.customer.platform.ingestion.engine.enums.IngestionStatus;
import com.jjx.customer.platform.ingestion.engine.enums.SourceType;
import com.jjx.customer.platform.ingestion.engine.fetcher.DocumentSource;
import com.jjx.customer.platform.ingestion.mapper.DocumentMapper;
import com.jjx.customer.platform.ingestion.mapper.IngestionTaskNodeMapper;
import com.jjx.customer.platform.storage.domain.dto.StoredFileDTO;
import com.jjx.customer.platform.storage.service.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

/**
 * 入库时可见范围的兜底单测（2026-12-04 终审补）：指定了文件集、但入库时它已经不在了（异步入库的窗口内被删），
 * 文档要收紧成 PRIVATE，不能按上传参数兜底——上传参数缺省是 PUBLIC，那样会把本该进（可能是私有的）文件集的文档直接公开。
 *
 * <p>对照用例：文件集还在时沿用文件集自己的可见范围，上传参数写什么都不生效。</p>
 */
class IngestionEngineServiceVisibilityTest {

    private static final long MISSING_COLLECTION_ID = 99L;
    private static final long PRIVATE_COLLECTION_ID = 5L;

    private DocCollectionMapper collectionMapper;
    private DocumentAccessService accessService;
    private DocumentMapper documentMapper;
    private IngestionEngineService service;

    @BeforeEach
    void setUp() {
        IngestionEngine engine = mock(IngestionEngine.class);
        IngestionPipelineService pipelineService = mock(IngestionPipelineService.class);
        FileStorageService fileStorageService = mock(FileStorageService.class);
        collectionMapper = mock(DocCollectionMapper.class);
        documentMapper = mock(DocumentMapper.class);
        accessService = mock(DocumentAccessService.class);
        // 规范化在这里只做原样返回：本测试关心的是「取谁的可见范围」，不是规范化规则（它有自己的单测）
        when(accessService.normalizeVisibility(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(pipelineService.getDefinition(anyString())).thenReturn(new PipelineDefinition());
        when(fileStorageService.upload(anyString(), any(byte[].class), anyString(), anyString()))
                .thenReturn(StoredFileDTO.builder().url("kb/a.txt").build());
        when(engine.execute(any(), any())).thenReturn(IngestionContext.builder()
                .status(IngestionStatus.COMPLETED).chunks(List.of()).build());
        service = new IngestionEngineService(engine, pipelineService, fileStorageService, documentMapper,
                collectionMapper, accessService, mock(IngestionTaskNodeMapper.class), mock(JdbcTemplate.class),
                new ObjectMapper(), mock(DocumentVersionStamp.class));
    }

    private static DocumentSource textSource() {
        return DocumentSource.builder().type(SourceType.FILE).fileName("a.txt").build();
    }

    private String ingestAndReturnVisibility(Long collectionId, String requestedVisibility) {
        service.executeTask("p1", textSource(), "知识库测试正文".getBytes(), "text/plain",
                collectionId, true, null, requestedVisibility, "7");
        ArgumentCaptor<DocumentEntity> saved = ArgumentCaptor.forClass(DocumentEntity.class);
        verify(documentMapper).insert(saved.capture());
        return saved.getValue().getVisibility();
    }

    @Test
    void 指定的文件集已不存在时_即使上传参数是PUBLIC也落为PRIVATE() {
        when(collectionMapper.selectById(MISSING_COLLECTION_ID)).thenReturn(null);

        assertEquals(DocumentAccessService.PRIVATE,
                ingestAndReturnVisibility(MISSING_COLLECTION_ID, DocumentAccessService.PUBLIC));
        // 没有拿上传参数去过规范化：文件集查不到时上传参数不参与决定（用 any() 而不是 anyString()，传 null 也算调用过）
        verify(accessService, never()).normalizeVisibility(any());
    }

    @Test
    void 文件集还在时沿用文件集自己的可见范围() {
        DocCollectionEntity target = new DocCollectionEntity();
        target.setId(PRIVATE_COLLECTION_ID);
        target.setVisibility(DocumentAccessService.PRIVATE);
        when(collectionMapper.selectById(PRIVATE_COLLECTION_ID)).thenReturn(target);

        assertEquals(DocumentAccessService.PRIVATE,
                ingestAndReturnVisibility(PRIVATE_COLLECTION_ID, DocumentAccessService.PUBLIC));
        verify(accessService).normalizeVisibility(DocumentAccessService.PRIVATE);
    }

    @Test
    void 不指定文件集时才用上传参数() {
        assertEquals(DocumentAccessService.PUBLIC, ingestAndReturnVisibility(null, DocumentAccessService.PUBLIC));
        verify(accessService).normalizeVisibility(DocumentAccessService.PUBLIC);
        verify(collectionMapper, never()).selectById(any());
    }
}
