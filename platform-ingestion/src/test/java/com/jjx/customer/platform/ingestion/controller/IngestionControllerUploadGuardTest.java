package com.jjx.customer.platform.ingestion.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import com.jjx.customer.platform.config.properties.RagStorageProperties;
import com.jjx.customer.platform.ingestion.acl.DocumentAccessService;
import com.jjx.customer.platform.ingestion.collection.domain.entity.DocCollectionEntity;
import com.jjx.customer.platform.ingestion.collection.mapper.DocCollectionMapper;
import com.jjx.customer.platform.ingestion.mapper.DocumentMapper;
import com.jjx.customer.platform.ingestion.mapper.IngestionTaskMapper;
import com.jjx.customer.platform.ingestion.mq.IngestionProducer;
import com.jjx.customer.platform.ingestion.service.IngestionResult;
import com.jjx.customer.platform.ingestion.service.IngestionService;
import com.jjx.customer.platform.storage.client.ObjectStorageClient;
import com.jjx.customer.platform.storage.service.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 上传入口对目标文件集的校验（2026-12-04 终审补）：指定了文件集时，文件集不存在、调用方无权管理
 * 都在入库之前以 404 拦下，同步与异步两个入口一致；不指定文件集时不做这项校验。
 *
 * <p><b>为什么值得测</b>：归集早就有属主校验，上传却没有——有上传权限的人可以把文档放进别人的文件集，
 * 或让自己的文档继承他人文件集的可见范围。校验一旦被挪到入库之后（或被删掉），测试会立刻变红。</p>
 */
class IngestionControllerUploadGuardTest {

    private static final long TARGET_ID = 5L;

    private IngestionService ingestionService;
    private FileStorageService fileStorageService;
    private IngestionProducer ingestionProducer;
    private IngestionTaskMapper taskMapper;
    private DocCollectionMapper collectionMapper;
    private DocumentAccessService accessService;
    private IngestionController controller;

    @BeforeEach
    void setUp() {
        ingestionService = mock(IngestionService.class);
        fileStorageService = mock(FileStorageService.class);
        ingestionProducer = mock(IngestionProducer.class);
        collectionMapper = mock(DocCollectionMapper.class);
        taskMapper = mock(IngestionTaskMapper.class);
        accessService = mock(DocumentAccessService.class);
        controller = new IngestionController(ingestionService, fileStorageService, ingestionProducer,
                mock(DocumentMapper.class), taskMapper, collectionMapper, accessService,
                mock(JdbcTemplate.class), mock(ObjectStorageClient.class), new RagStorageProperties());
    }

    private static MockMultipartFile textFile() {
        return new MockMultipartFile("file", "a.txt", "text/plain", "知识库测试正文".getBytes());
    }

    private static DocCollectionEntity target() {
        DocCollectionEntity target = new DocCollectionEntity();
        target.setId(TARGET_ID);
        target.setVisibility(DocumentAccessService.PRIVATE);
        return target;
    }

    @Test
    void 同步上传到不存在的文件集404且不入库() {
        when(collectionMapper.selectById(99L)).thenReturn(null);

        ResourceNotFoundException error = assertThrows(ResourceNotFoundException.class,
                () -> controller.upload(textFile(), 99L, true, "PUBLIC"));

        assertEquals("目标集合不存在: 99", error.getMessage());
        verifyNoInteractions(ingestionService, accessService);
    }

    @Test
    void 同步上传到无权管理的文件集404且不入库() {
        DocCollectionEntity target = target();
        when(collectionMapper.selectById(TARGET_ID)).thenReturn(target);
        doThrow(new ResourceNotFoundException("无权"))
                .when(accessService).requireCollectionManageable(target);

        assertThrows(ResourceNotFoundException.class,
                () -> controller.upload(textFile(), TARGET_ID, true, "PUBLIC"));

        verifyNoInteractions(ingestionService);
    }

    @Test
    void 同步上传到自己可管理的文件集正常入库() {
        DocCollectionEntity target = target();
        when(collectionMapper.selectById(TARGET_ID)).thenReturn(target);
        IngestionResult result = new IngestionResult("doc-1", "a.txt", 3, "DONE");
        when(ingestionService.ingest(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(result);

        IngestionResult actual = controller.upload(textFile(), TARGET_ID, true, "PUBLIC");

        assertEquals(result, actual);
        verify(accessService).requireCollectionManageable(target);
    }

    @Test
    void 不指定文件集时不查文件集直接入库() {
        IngestionResult result = new IngestionResult("doc-2", "a.txt", 1, "DONE");
        when(ingestionService.ingest(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(result);

        controller.upload(textFile(), null, true, "PUBLIC");

        verifyNoInteractions(collectionMapper, accessService);
    }

    @Test
    void 异步上传到不存在的文件集404且不建任务() {
        when(collectionMapper.selectById(99L)).thenReturn(null);

        assertThrows(ResourceNotFoundException.class,
                () -> controller.uploadAsync(textFile(), 99L, "PUBLIC"));

        verifyNoInteractions(fileStorageService, taskMapper, ingestionProducer);
    }

    @Test
    void 异步上传到无权管理的文件集404且不建任务() {
        DocCollectionEntity target = target();
        when(collectionMapper.selectById(TARGET_ID)).thenReturn(target);
        doThrow(new ResourceNotFoundException("无权"))
                .when(accessService).requireCollectionManageable(target);

        assertThrows(ResourceNotFoundException.class,
                () -> controller.uploadAsync(textFile(), TARGET_ID, "PUBLIC"));

        verifyNoInteractions(fileStorageService, taskMapper, ingestionProducer);
    }
}
