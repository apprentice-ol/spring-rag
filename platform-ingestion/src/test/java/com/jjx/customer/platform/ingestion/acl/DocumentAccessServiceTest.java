package com.jjx.customer.platform.ingestion.acl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.toolkit.Db;
import com.jjx.customer.platform.cache.DocumentVersionStamp;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.auth.RbacSubjectDirectory;
import com.jjx.customer.platform.common.exception.ClientException;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import com.jjx.customer.platform.document.AccessScope;
import com.jjx.customer.platform.ingestion.acl.mapper.DocAclMapper;
import com.jjx.customer.platform.ingestion.collection.domain.entity.DocCollectionEntity;
import com.jjx.customer.platform.ingestion.collection.mapper.DocCollectionMapper;
import com.jjx.customer.platform.ingestion.domain.entity.DocumentEntity;
import com.jjx.customer.platform.ingestion.mapper.DocumentMapper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 文档可见范围与 ACL 核心单测（Mockito 全 mock，不碰数据库）：
 * PUBLIC / PRIVATE 判定、集合内文档跟随集合、read-all 全放行、无身份仅见 PUBLIC、
 * ROLE / USER ACL 命中、AccessScope 形态切换与 scopeKey 确定性、删私有集合继承、
 * 更新集合可见范围同步文档、集合内文档禁设独立可见范围、归集 / 移出的口径同步。
 *
 * <p><b>为什么值得测</b>：判权逻辑错了不报错，只会静默泄露或静默 404——这里把每条规则的
 * 通过 / 拒绝两侧都钉住（口径同 ConversationAccessServiceTest）。</p>
 */
class DocumentAccessServiceTest {

    private static final String OWNER = "10";
    private static final String OTHER = "11";
    private static final String ROLE_ID = "7";
    private static final long COLLECTION_ID = 5L;

    private DocumentMapper documentMapper;
    private DocCollectionMapper collectionMapper;
    private DocAclMapper aclMapper;
    private DocumentVersionStamp versionStamp;

    @SuppressWarnings("unchecked")
    private ObjectProvider<RbacSubjectDirectory> directoryProvider;

    private DocumentAccessService service;

    @BeforeEach
    void setUp() {
        // 脱离 MyBatis 运行时 LambdaQueryWrapper 需要实体的 TableInfo 缓存（幂等），同 RbacMapperTestSupport 口径
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DocumentEntity.class);
        TableInfoHelper.initTableInfo(assistant, DocCollectionEntity.class);
        TableInfoHelper.initTableInfo(assistant, DocAclEntity.class);
        documentMapper = mock(DocumentMapper.class);
        collectionMapper = mock(DocCollectionMapper.class);
        aclMapper = mock(DocAclMapper.class);
        versionStamp = mock(DocumentVersionStamp.class);
        directoryProvider = mock(ObjectProvider.class);
        when(directoryProvider.getIfAvailable()).thenReturn(stubDirectory());
        service = new DocumentAccessService(documentMapper, collectionMapper, aclMapper,
                versionStamp, directoryProvider);
    }

    @AfterEach
    void tearDown() {
        // 容器线程复用，不清会串到下一个用例（与生产 JwtAuthFilter 的 finally clear 口径一致）
        CurrentUserHolder.clear();
    }

    /** 主体目录桩：EDITOR→ROLE_ID 的角色码映射与展示名 */
    private RbacSubjectDirectory stubDirectory() {
        return new RbacSubjectDirectory() {
            @Override
            public List<RoleSubject> listEnabledRoles() {
                return List.of(new RoleSubject(ROLE_ID, "EDITOR", "编辑"));
            }

            @Override
            public List<UserSubject> listEnabledUsers() {
                return List.of(new UserSubject(OWNER, "zhangsan", "张三"));
            }

            @Override
            public Set<String> roleIdsByCodes(Collection<String> roleCodes) {
                if (roleCodes != null && roleCodes.contains("EDITOR")) {
                    return Set.of(ROLE_ID);
                }
                return Set.of();
            }

            @Override
            public java.util.Map<String, String> roleNamesByIds(Collection<String> roleIds) {
                if (roleIds != null && roleIds.contains(ROLE_ID)) {
                    return java.util.Map.of(ROLE_ID, "编辑");
                }
                return java.util.Map.of();
            }

            @Override
            public java.util.Map<String, String> userDisplayNamesByIds(Collection<String> userIds) {
                if (userIds != null && userIds.contains(OWNER)) {
                    return java.util.Map.of(OWNER, "张三");
                }
                return java.util.Map.of();
            }
        };
    }

    /** 登录为指定用户：roles 为角色码集合，permissions 为权限码集合 */
    private void login(String userId, Set<String> roles, String... permissions) {
        CurrentUserHolder.set(new AuthPrincipal(userId, userId, userId, roles, Set.of(permissions)));
    }

    private static DocumentEntity doc(String docId, Long collectionId, String ownerUserId, String visibility) {
        DocumentEntity d = new DocumentEntity();
        d.setDocId(docId);
        d.setCollectionId(collectionId);
        d.setOwnerUserId(ownerUserId);
        d.setVisibility(visibility);
        return d;
    }

    private static DocCollectionEntity collection(long id, String ownerUserId, String visibility) {
        DocCollectionEntity c = new DocCollectionEntity();
        c.setId(id);
        c.setOwnerUserId(ownerUserId);
        c.setVisibility(visibility);
        return c;
    }

    private static DocAclEntity aclRow(String targetType, String targetId, String subjectType, String subjectId) {
        DocAclEntity row = new DocAclEntity();
        row.setTargetType(targetType);
        row.setTargetId(targetId);
        row.setSubjectType(subjectType);
        row.setSubjectId(subjectId);
        return row;
    }

    /** 渲染 wrapper（填充参数）并返回参数值集合：嵌套 lambda 与外层共享参数表 */
    private static Collection<Object> paramsOf(AbstractWrapper<?, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs().values();
    }

    /** ACL 查询桩路由：参数含 userId 的视为"当前用户命中行"查询，其余视为"目标授权行"查询 */
    private void stubAclSelectList(List<DocAclEntity> userHits, List<DocAclEntity> targetRows) {
        when(aclMapper.selectList(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<DocAclEntity> wrapper = inv.getArgument(0);
            if (wrapper == null) {
                // 重复打桩时 Mockito 会以 null 参数探测调用，直接按空结果处理
                return List.of();
            }
            Collection<Object> params = paramsOf(wrapper);
            if (params.contains(OTHER)) {
                return userHits;
            }
            return targetRows;
        });
    }

    private void stubAllDocs(List<DocumentEntity> docs) {
        when(documentMapper.selectList(any())).thenReturn(docs);
    }

    private void stubAllCollections(List<DocCollectionEntity> collections) {
        when(collectionMapper.selectList(any())).thenReturn(collections);
    }

    // ==================== AccessScope 值对象 ====================

    @Test
    void accessScope_all与none的allows语义与scopeKey() {
        AccessScope all = AccessScope.all();
        AccessScope none = AccessScope.none();
        assertTrue(all.isAll());
        assertTrue(all.allows("d1"));
        assertEquals("all", all.scopeKey());
        assertTrue(none.isNone());
        assertFalse(none.allows("d1"));
        assertEquals("none", none.scopeKey());
        assertEquals(Set.of(), all.docIds());
    }

    @Test
    void accessScope_include与exclude切换且scopeKey确定性() {
        AccessScope include = AccessScope.include(List.of("d2", "d1"));
        AccessScope includeAgain = AccessScope.include(List.of("d1", "d2", "d1"));
        assertTrue(include.allows("d1"));
        assertFalse(include.allows("d3"));
        // 入参顺序与重复不影响指纹（字典序 + 去重）
        assertEquals(include.scopeKey(), includeAgain.scopeKey());
        assertTrue(include.scopeKey().startsWith("inc:"));
        assertEquals(Set.of("d1", "d2"), include.docIds());

        AccessScope exclude = AccessScope.exclude(List.of("d1"));
        assertTrue(exclude.allows("d2"));
        assertFalse(exclude.allows("d1"));
        assertTrue(exclude.scopeKey().startsWith("exc:"));
        // include 与 exclude 前缀不同，即使集合内容相同
        assertFalse(include.scopeKey().equals(exclude.scopeKey()));
    }

    @Test
    void accessScope_docIds不可变() {
        AccessScope scope = AccessScope.include(List.of("d1", "d2"));
        assertThrows(UnsupportedOperationException.class, () -> scope.docIds().add("d3"));
    }

    // ==================== 规范化 ====================

    @Test
    void 可见范围规范化_空白默认PUBLIC_大小写不敏感_非法抛400() {
        assertEquals(DocumentAccessService.PUBLIC, service.normalizeVisibility(null));
        assertEquals(DocumentAccessService.PUBLIC, service.normalizeVisibility("  "));
        assertEquals(DocumentAccessService.PRIVATE, service.normalizeVisibility("private"));
        assertEquals(DocumentAccessService.PUBLIC, service.normalizeVisibility("Public"));
        ClientException e = assertThrows(ClientException.class, () -> service.normalizeVisibility("SECRET"));
        assertTrue(e.getMessage().contains("SECRET"));
    }

    // ==================== resolveCurrentUserScope ====================

    @Test
    void readAll权限直接all不查库不查ACL() {
        login(OTHER, Set.of("USER"), "knowledge:document:read-all");
        stubAllDocs(List.of(doc("d1", null, OWNER, DocumentAccessService.PRIVATE)));
        stubAllCollections(List.of(collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE)));
        AccessScope scope = service.resolveCurrentUserScope();
        assertTrue(scope.isAll());
        verify(aclMapper, never()).selectList(any());
    }

    @Test
    void 全库无PRIVATE数据零ACL查询快速all() {
        login(OTHER, Set.of("USER"));
        stubAllDocs(List.of(doc("d1", null, OWNER, DocumentAccessService.PUBLIC)));
        stubAllCollections(List.of(collection(COLLECTION_ID, OWNER, DocumentAccessService.PUBLIC)));
        AccessScope scope = service.resolveCurrentUserScope();
        assertTrue(scope.isAll());
        verify(aclMapper, never()).selectList(any());
    }

    @Test
    void 无身份仅见PUBLIC文档() {
        // 不登录（CurrentUserHolder 无 principal）
        stubAllDocs(List.of(
                doc("pub", null, OWNER, DocumentAccessService.PUBLIC),
                doc("priv", null, OWNER, DocumentAccessService.PRIVATE)));
        stubAllCollections(List.of());
        stubAclSelectList(List.of(), List.of());
        AccessScope scope = service.resolveCurrentUserScope();
        assertEquals(AccessScope.Mode.INCLUDE, scope.mode());
        assertEquals(Set.of("pub"), scope.docIds());
        assertFalse(scope.allows("priv"));
    }

    @Test
    void 可见数多用exclude_可见数少用include() {
        login(OTHER, Set.of("USER"));
        // 5 篇隐藏 1 篇：可见 1 <= 6/2 → INCLUDE(可见那篇)
        stubAllDocs(List.of(
                doc("v1", null, OTHER, DocumentAccessService.PRIVATE),
                doc("h1", null, OWNER, DocumentAccessService.PRIVATE),
                doc("h2", null, OWNER, DocumentAccessService.PRIVATE),
                doc("h3", null, OWNER, DocumentAccessService.PRIVATE),
                doc("h4", null, OWNER, DocumentAccessService.PRIVATE),
                doc("h5", null, OWNER, DocumentAccessService.PRIVATE)));
        stubAllCollections(List.of());
        stubAclSelectList(List.of(), List.of());
        AccessScope scope = service.resolveCurrentUserScope();
        assertEquals(AccessScope.Mode.INCLUDE, scope.mode());
        assertEquals(Set.of("v1"), scope.docIds());

        // 5 篇可见 1 篇隐藏：可见 5 > 6/2 → EXCLUDE(隐藏那篇)
        stubAllDocs(List.of(
                doc("v1", null, OTHER, DocumentAccessService.PRIVATE),
                doc("v2", null, OTHER, DocumentAccessService.PRIVATE),
                doc("v3", null, OTHER, DocumentAccessService.PRIVATE),
                doc("v4", null, OTHER, DocumentAccessService.PRIVATE),
                doc("v5", null, OTHER, DocumentAccessService.PRIVATE),
                doc("h1", null, OWNER, DocumentAccessService.PRIVATE)));
        AccessScope excludeScope = service.resolveCurrentUserScope();
        assertEquals(AccessScope.Mode.EXCLUDE, excludeScope.mode());
        assertEquals(Set.of("h1"), excludeScope.docIds());
        assertTrue(excludeScope.allows("v1"));
    }

    @Test
    void 全不可见返回none_USER与ROLE授权命中进入可见集() {
        // 全部隐藏且无授权 → NONE
        stubAllDocs(List.of(doc("h1", null, OWNER, DocumentAccessService.PRIVATE)));
        stubAllCollections(List.of());
        stubAclSelectList(List.of(), List.of());
        login(OTHER, Set.of("USER"));
        assertTrue(service.resolveCurrentUserScope().isNone());

        // USER 授权行命中 → 该文档可见
        stubAllDocs(List.of(
                doc("h1", null, OWNER, DocumentAccessService.PRIVATE),
                doc("h2", null, OWNER, DocumentAccessService.PRIVATE)));
        stubAclSelectList(List.of(aclRow(DocumentAccessService.TARGET_DOCUMENT, "h2",
                DocumentAccessService.SUBJECT_USER, OTHER)), List.of());
        AccessScope userGranted = service.resolveCurrentUserScope();
        assertEquals(AccessScope.Mode.INCLUDE, userGranted.mode());
        assertEquals(Set.of("h2"), userGranted.docIds());

        // ROLE 授权行命中（角色码经 SPI 映射为 id）→ 该文档可见
        stubAclSelectList(List.of(aclRow(DocumentAccessService.TARGET_DOCUMENT, "h2",
                DocumentAccessService.SUBJECT_ROLE, ROLE_ID)), List.of());
        login(OTHER, Set.of("EDITOR"));
        AccessScope roleGranted = service.resolveCurrentUserScope();
        assertTrue(roleGranted.allows("h2"));
        assertFalse(roleGranted.allows("h1"));
    }

    // ==================== 单篇判定：canReadDocument / requireReadableDocument ====================

    @Test
    void private独立文档owner可见无需查ACL() {
        login(OWNER, Set.of("USER"));
        DocumentEntity ownDoc = doc("d1", null, OWNER, DocumentAccessService.PRIVATE);
        assertTrue(service.canReadDocument(ownDoc));
        verify(aclMapper, never()).selectCount(any());
    }

    @Test
    void USER授权命中可见未命中不可见() {
        login(OTHER, Set.of("USER"));
        DocumentEntity doc = doc("d1", null, OWNER, DocumentAccessService.PRIVATE);
        when(aclMapper.selectCount(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<DocAclEntity> wrapper = inv.getArgument(0);
            // 命中目标过滤必须同时含 DOCUMENT 与 docId（防 OR 泄漏到其他目标的越权）
            Collection<Object> params = paramsOf(wrapper);
            if (params.contains("d1") && params.contains(DocumentAccessService.TARGET_DOCUMENT)) {
                return 1L;
            }
            return 0L;
        });
        assertTrue(service.canReadDocument(doc));
        assertFalse(service.canReadDocument(doc("d2", null, OWNER, DocumentAccessService.PRIVATE)));
    }

    @Test
    void ROLE授权命中可见() {
        login(OTHER, Set.of("EDITOR"));
        DocumentEntity doc = doc("d1", null, OWNER, DocumentAccessService.PRIVATE);
        when(aclMapper.selectCount(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<DocAclEntity> wrapper = inv.getArgument(0);
            if (paramsOf(wrapper).contains(ROLE_ID)) {
                return 1L;
            }
            return 0L;
        });
        assertTrue(service.canReadDocument(doc));
    }

    @Test
    void 集合内文档跟随集合判定_private集合private文档owner之外不可见() {
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(
                collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE));
        DocumentEntity inCollection = doc("d1", COLLECTION_ID, null, DocumentAccessService.PRIVATE);
        // owner 可见
        login(OWNER, Set.of("USER"));
        assertTrue(service.canReadDocument(inCollection));
        // 非 owner 无授权不可见（文档 visibility 与集合同为 PRIVATE，但判定以集合为准）
        login(OTHER, Set.of("USER"));
        when(aclMapper.selectCount(any())).thenReturn(0L);
        assertFalse(service.canReadDocument(inCollection));
    }

    @Test
    void public集合内的private文档随集合公开_集合已删按不可见() {
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(
                collection(COLLECTION_ID, OWNER, DocumentAccessService.PUBLIC));
        DocumentEntity doc = doc("d1", COLLECTION_ID, null, DocumentAccessService.PRIVATE);
        login(OTHER, Set.of("USER"));
        assertTrue(service.canReadDocument(doc));

        // 集合不存在（已删）→ 不可见
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(null);
        assertFalse(service.canReadDocument(doc));
    }

    @Test
    void requireReadableDocument不存在或不可见统一404() {
        when(documentMapper.selectOne(any())).thenReturn(null);
        ResourceNotFoundException missing = assertThrows(ResourceNotFoundException.class,
                () -> service.requireReadableDocument("ghost"));
        assertTrue(missing.getMessage().contains("ghost"));

        login(OTHER, Set.of("USER"));
        DocumentEntity hidden = doc("d1", null, OWNER, DocumentAccessService.PRIVATE);
        when(documentMapper.selectOne(any())).thenReturn(hidden);
        when(aclMapper.selectCount(any())).thenReturn(0L);
        ResourceNotFoundException forbidden = assertThrows(ResourceNotFoundException.class,
                () -> service.requireReadableDocument("d1"));
        assertTrue(forbidden.getMessage().contains("d1"));

        // owner 读同一篇通过
        login(OWNER, Set.of("USER"));
        assertEquals("d1", service.requireReadableDocument("d1").getDocId());
    }

    // ==================== 集合列表过滤 ====================

    @Test
    void 集合列表按owner与ACL过滤_public集合不过滤() {
        List<DocCollectionEntity> all = List.of(
                collection(1L, OWNER, DocumentAccessService.PRIVATE),
                collection(2L, OTHER, DocumentAccessService.PRIVATE),
                collection(3L, OWNER, DocumentAccessService.PUBLIC));
        // owner 视角：自己的私有 + 公开
        login(OWNER, Set.of("USER"));
        List<DocCollectionEntity> ownerView = service.filterVisibleCollections(all);
        assertEquals(2, ownerView.size());
        assertEquals(Set.of(1L, 3L), Set.of(ownerView.get(0).getId(), ownerView.get(1).getId()));

        // USER 授权了集合 2 → 也可见
        login(OTHER, Set.of("USER"));
        when(aclMapper.selectList(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<DocAclEntity> wrapper = inv.getArgument(0);
            if (paramsOf(wrapper).contains(OTHER)) {
                return List.of(aclRow(DocumentAccessService.TARGET_COLLECTION, "2",
                        DocumentAccessService.SUBJECT_USER, OTHER));
            }
            return List.of();
        });
        List<DocCollectionEntity> grantedView = service.filterVisibleCollections(all);
        assertEquals(2, grantedView.size());
        assertEquals(Set.of(2L, 3L), Set.of(grantedView.get(0).getId(), grantedView.get(1).getId()));
    }

    // ==================== 可见范围读写 ====================

    @Test
    void 更新集合可见范围PRIVATE同步集合内文档并替换授权行bump() {
        login(OWNER, Set.of("USER"));
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(
                collection(COLLECTION_ID, OWNER, DocumentAccessService.PUBLIC));
        // 返回视图会重查授权行（验证落库口径），桩按已写入的两行回
        when(aclMapper.selectList(any())).thenReturn(List.of(
                aclRow(DocumentAccessService.TARGET_COLLECTION, "5", DocumentAccessService.SUBJECT_ROLE, ROLE_ID),
                aclRow(DocumentAccessService.TARGET_COLLECTION, "5", DocumentAccessService.SUBJECT_USER, OWNER)));
        VisibilityUpdateRequest request = new VisibilityUpdateRequest("PRIVATE", List.of(
                new AclEntryInput(DocumentAccessService.SUBJECT_ROLE, ROLE_ID),
                new AclEntryInput(DocumentAccessService.SUBJECT_USER, OWNER),
                // 重复条目去重
                new AclEntryInput(DocumentAccessService.SUBJECT_USER, OWNER)));

        VisibilityView view = service.updateCollectionVisibility(COLLECTION_ID, request);

        assertEquals(DocumentAccessService.PRIVATE, view.visibility());
        assertEquals(2, view.acl().size());
        assertEquals("编辑", view.acl().get(0).subjectName());
        assertEquals("张三", view.acl().get(1).subjectName());
        // 集合实体已回写
        ArgumentCaptor<DocCollectionEntity> collectionCaptor = ArgumentCaptor.forClass(DocCollectionEntity.class);
        verify(collectionMapper).updateById(collectionCaptor.capture());
        assertEquals(DocumentAccessService.PRIVATE, collectionCaptor.getValue().getVisibility());
        // 集合内文档 visibility 全量镜像
        ArgumentCaptor<LambdaUpdateWrapper<DocumentEntity>> docUpdateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(documentMapper).update(isNull(), docUpdateCaptor.capture());
        LambdaUpdateWrapper<DocumentEntity> docUpdate = docUpdateCaptor.getValue();
        assertTrue(docUpdate.getSqlSet().contains("visibility"));
        assertTrue(paramsOf(docUpdate).contains(DocumentAccessService.PRIVATE));
        assertTrue(paramsOf(docUpdate).contains(COLLECTION_ID));
        // 授权行先删后插、去重后 2 行
        verify(aclMapper).delete(any());
        ArgumentCaptor<DocAclEntity> aclCaptor = ArgumentCaptor.forClass(DocAclEntity.class);
        verify(aclMapper, org.mockito.Mockito.times(2)).insert(aclCaptor.capture());
        Set<String> subjects = new LinkedHashSet<>();
        for (DocAclEntity row : aclCaptor.getAllValues()) {
            assertEquals(DocumentAccessService.TARGET_COLLECTION, row.getTargetType());
            assertEquals("5", row.getTargetId());
            subjects.add(row.getSubjectType() + ":" + row.getSubjectId());
        }
        assertEquals(Set.of("ROLE:7", "USER:10"), subjects);
        verify(versionStamp).bump(COLLECTION_ID);
    }

    @Test
    void 更新集合可见范围PUBLIC清空授权行() {
        login(OWNER, Set.of("USER"));
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(
                collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE));
        VisibilityUpdateRequest request = new VisibilityUpdateRequest("public",
                List.of(new AclEntryInput(DocumentAccessService.SUBJECT_USER, OTHER)));

        VisibilityView view = service.updateCollectionVisibility(COLLECTION_ID, request);

        assertEquals(DocumentAccessService.PUBLIC, view.visibility());
        assertTrue(view.acl().isEmpty());
        verify(aclMapper).delete(any());
        verify(aclMapper, never()).insert(any(DocAclEntity.class));
        ArgumentCaptor<LambdaUpdateWrapper<DocumentEntity>> docUpdateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(documentMapper).update(isNull(), docUpdateCaptor.capture());
        assertTrue(paramsOf(docUpdateCaptor.getValue()).contains(DocumentAccessService.PUBLIC));
    }

    @Test
    void 更新不存在的集合抛404() {
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(null);
        assertThrows(ResourceNotFoundException.class, () ->
                service.updateCollectionVisibility(COLLECTION_ID,
                        new VisibilityUpdateRequest("PRIVATE", List.of())));
        assertThrows(ResourceNotFoundException.class, () -> service.getCollectionVisibility(COLLECTION_ID));
    }

    @Test
    void 集合内文档禁设独立可见范围返回400() {
        login(OWNER, Set.of("USER"));
        DocumentEntity doc = doc("d1", COLLECTION_ID, OWNER, DocumentAccessService.PUBLIC);
        when(documentMapper.selectOne(any())).thenReturn(doc);
        ClientException getError = assertThrows(ClientException.class,
                () -> service.getDocumentVisibility("d1"));
        assertTrue(getError.getMessage().contains("文件集"));
        ClientException updateError = assertThrows(ClientException.class, () ->
                service.updateDocumentVisibility("d1",
                        new VisibilityUpdateRequest("PRIVATE", List.of())));
        assertTrue(updateError.getMessage().contains("文件集"));
    }

    @Test
    void 独立文档可见范围读写_视图回显主体名() {
        login(OWNER, Set.of("USER"));
        DocumentEntity doc = doc("d1", null, OWNER, DocumentAccessService.PRIVATE);
        when(documentMapper.selectOne(any())).thenReturn(doc);
        when(aclMapper.selectList(any())).thenReturn(List.of(
                aclRow(DocumentAccessService.TARGET_DOCUMENT, "d1", DocumentAccessService.SUBJECT_ROLE, ROLE_ID),
                aclRow(DocumentAccessService.TARGET_DOCUMENT, "d1", DocumentAccessService.SUBJECT_USER, OWNER)));
        VisibilityView view = service.getDocumentVisibility("d1");
        assertEquals(DocumentAccessService.PRIVATE, view.visibility());
        assertEquals(2, view.acl().size());
        assertEquals("编辑", view.acl().get(0).subjectName());
        assertEquals("张三", view.acl().get(1).subjectName());

        VisibilityView updated = service.updateDocumentVisibility("d1",
                new VisibilityUpdateRequest("PRIVATE", List.of(
                        new AclEntryInput(DocumentAccessService.SUBJECT_USER, OTHER))));
        assertEquals(DocumentAccessService.PRIVATE, updated.visibility());
        verify(documentMapper).updateById(doc);
        verify(versionStamp).bump(null);
    }

    @Test
    void 可见范围管理属主防越权_非owner无readAll抛404_owner与readAll可操作() {
        DocCollectionEntity coll = collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE);
        DocumentEntity ownDoc = doc("d1", null, OWNER, DocumentAccessService.PRIVATE);
        DocumentEntity orphanDoc = doc("d-orphan", null, null, DocumentAccessService.PRIVATE);
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(coll);
        when(documentMapper.selectOne(any())).thenReturn(ownDoc);
        when(aclMapper.selectList(any())).thenReturn(List.of());

        // 非 owner 且无 read-all（即便有 assign 权限）→ 全部 404 且不写库
        login(OTHER, Set.of("USER"), "knowledge:document:assign");
        assertThrows(ResourceNotFoundException.class, () -> service.getCollectionVisibility(COLLECTION_ID));
        assertThrows(ResourceNotFoundException.class, () ->
                service.updateCollectionVisibility(COLLECTION_ID, new VisibilityUpdateRequest("PUBLIC", List.of())));
        assertThrows(ResourceNotFoundException.class, () -> service.getDocumentVisibility("d1"));
        assertThrows(ResourceNotFoundException.class, () ->
                service.updateDocumentVisibility("d1", new VisibilityUpdateRequest("PUBLIC", List.of())));
        verify(collectionMapper, never()).updateById(any(DocCollectionEntity.class));
        verify(documentMapper, never()).updateById(any(DocumentEntity.class));

        // 未登录访问 ownerUserId 为 null 的历史文档也必须抛 404（不得因 Objects.equals(null, null) 误放行）
        CurrentUserHolder.clear();
        when(documentMapper.selectOne(any())).thenReturn(orphanDoc);
        assertThrows(ResourceNotFoundException.class, () -> service.getDocumentVisibility("d-orphan"));

        // owner 本人可读写
        when(documentMapper.selectOne(any())).thenReturn(ownDoc);
        login(OWNER, Set.of("USER"));
        assertEquals(DocumentAccessService.PRIVATE, service.getCollectionVisibility(COLLECTION_ID).visibility());
        assertEquals(DocumentAccessService.PRIVATE, service.getDocumentVisibility("d1").visibility());

        // 非 owner 但拥有 knowledge:document:read-all 可读写
        login(OTHER, Set.of("ADMIN"), "knowledge:document:read-all");
        assertEquals(DocumentAccessService.PRIVATE, service.getCollectionVisibility(COLLECTION_ID).visibility());
        assertEquals(DocumentAccessService.PUBLIC,
                service.updateCollectionVisibility(COLLECTION_ID, new VisibilityUpdateRequest("PUBLIC", List.of()))
                        .visibility());
        assertEquals(DocumentAccessService.PRIVATE, service.getDocumentVisibility("d1").visibility());
        assertEquals(DocumentAccessService.PUBLIC,
                service.updateDocumentVisibility("d1", new VisibilityUpdateRequest("PUBLIC", List.of()))
                        .visibility());
    }

    // ==================== 写操作属主校验 ====================

    @Test
    void 文件集写操作属主校验_非owner无readAll抛404_owner与readAll放行() {
        DocCollectionEntity coll = collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE);

        // 非 owner 且无 read-all（即便有 assign 权限）→ 404，消息不带集合存在性泄漏
        login(OTHER, Set.of("USER"), "knowledge:document:assign");
        ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
                () -> service.requireCollectionManageable(coll));
        assertTrue(e.getMessage().contains("集合"));

        // owner 本人放行
        login(OWNER, Set.of("USER"));
        service.requireCollectionManageable(coll);

        // 非 owner 但拥有 knowledge:document:read-all 放行
        login(OTHER, Set.of("ADMIN"), "knowledge:document:read-all");
        service.requireCollectionManageable(coll);
    }

    @Test
    void 独立文档写操作属主校验_非owner无readAll抛404_owner与readAll放行() {
        DocumentEntity ownDoc = doc("d1", null, OWNER, DocumentAccessService.PRIVATE);

        login(OTHER, Set.of("USER"), "knowledge:document:assign");
        ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
                () -> service.requireDocumentManageable(ownDoc));
        assertTrue(e.getMessage().contains("d1"));

        login(OWNER, Set.of("USER"));
        service.requireDocumentManageable(ownDoc);

        login(OTHER, Set.of("ADMIN"), "knowledge:document:read-all");
        service.requireDocumentManageable(ownDoc);
        // 独立文档路径属主判定只用内存材料，全程不查集合表
        verify(collectionMapper, never()).selectById(any());
    }

    @Test
    void 集合内文档写操作校验_集合owner放行_无关用户抛404() {
        // 文档属主为 null（历史数据），挂在 OWNER 的集合里：集合 owner 与文档 owner 同权
        DocumentEntity inCollection = doc("d1", COLLECTION_ID, null, DocumentAccessService.PRIVATE);
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(
                collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE));

        // 与文档、集合两个属主都无关的用户 → 404
        login(OTHER, Set.of("USER"));
        assertThrows(ResourceNotFoundException.class, () -> service.requireDocumentManageable(inCollection));

        // 集合 owner（非文档属主）放行
        login(OWNER, Set.of("USER"));
        service.requireDocumentManageable(inCollection);
    }

    // ==================== 生命周期同步 ====================

    @Test
    void 删私有集合继承可见范围与ACL_再清集合授权行() {
        DocCollectionEntity collection = collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE);
        List<DocumentEntity> docs = List.of(doc("d1", COLLECTION_ID, null, null),
                doc("d2", COLLECTION_ID, "", null));
        List<DocAclEntity> collectionAcl = List.of(
                aclRow(DocumentAccessService.TARGET_COLLECTION, "5", DocumentAccessService.SUBJECT_ROLE, ROLE_ID));
        when(aclMapper.selectList(any())).thenReturn(collectionAcl);

        try (MockedStatic<Db> db = mockStatic(Db.class)) {
            service.inheritCollectionVisibilityOnDelete(collection, docs);
            db.verify(() -> Db.saveBatch(anyCollection()));
        }
        // 文档可见范围镜像集合口径（PRIVATE），owner 空白回填集合 owner
        ArgumentCaptor<LambdaUpdateWrapper<DocumentEntity>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(documentMapper, org.mockito.Mockito.times(2)).update(isNull(), updateCaptor.capture());
        LambdaUpdateWrapper<DocumentEntity> visibilityUpdate = updateCaptor.getAllValues().get(0);
        LambdaUpdateWrapper<DocumentEntity> ownerUpdate = updateCaptor.getAllValues().get(1);
        assertTrue(visibilityUpdate.getSqlSet().contains("visibility"));
        assertTrue(paramsOf(visibilityUpdate).contains(DocumentAccessService.PRIVATE));
        assertTrue(ownerUpdate.getSqlSet().contains("owner_user_id"));
        assertTrue(paramsOf(ownerUpdate).contains(OWNER));
        // 文档旧 ACL 先清（in docId），集合自己的授权行最后删
        ArgumentCaptor<LambdaQueryWrapper<DocAclEntity>> deleteCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(aclMapper, org.mockito.Mockito.times(2)).delete(deleteCaptor.capture());
        List<LambdaQueryWrapper<DocAclEntity>> deletes = deleteCaptor.getAllValues();
        assertTrue(paramsOf(deletes.get(0)).contains("d1"));
        assertTrue(paramsOf(deletes.get(0)).contains("d2"));
        assertTrue(paramsOf(deletes.get(1)).contains("5"));
        // 集合与全库版本都 bump
        verify(versionStamp).bump(COLLECTION_ID);
        verify(versionStamp).bump(null);
    }

    @Test
    void 删public集合继承公开_无ACL复制() {
        DocCollectionEntity collection = collection(COLLECTION_ID, OWNER, DocumentAccessService.PUBLIC);
        List<DocumentEntity> docs = List.of(doc("d1", COLLECTION_ID, null, DocumentAccessService.PRIVATE));
        service.inheritCollectionVisibilityOnDelete(collection, docs);
        ArgumentCaptor<LambdaUpdateWrapper<DocumentEntity>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(documentMapper, org.mockito.Mockito.times(2)).update(isNull(), updateCaptor.capture());
        assertTrue(paramsOf(updateCaptor.getAllValues().get(0)).contains(DocumentAccessService.PUBLIC));
        // PUBLIC 不复制 ACL；仅删集合自己的授权行
        verify(aclMapper, org.mockito.Mockito.times(1)).delete(any());
        verify(aclMapper, never()).selectList(any());
    }

    @Test
    void 归集移入同步目标集合口径() {
        // 移入：文档 visibility 改为 PUBLIC 集合的口径
        List<DocumentEntity> moving = new ArrayList<>();
        moving.add(doc("d1", 9L, null, DocumentAccessService.PRIVATE));
        when(collectionMapper.selectById(3L)).thenReturn(collection(3L, OWNER, DocumentAccessService.PUBLIC));
        service.syncOnAssign(3L, moving);
        ArgumentCaptor<LambdaUpdateWrapper<DocumentEntity>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(documentMapper).update(isNull(), updateCaptor.capture());
        assertTrue(paramsOf(updateCaptor.getValue()).contains(DocumentAccessService.PUBLIC));
        assertTrue(paramsOf(updateCaptor.getValue()).contains("d1"));
        verify(versionStamp).bump(3L);
        verify(versionStamp).bump(null);
    }

    @Test
    void 移出私有集合继承集合ACL为文档ACL() {
        // 文档 d1、d2 此前属于私有集合 5（快照在更新前取，collectionId 仍是 5）
        List<DocumentEntity> movingOut = List.of(
                doc("d1", COLLECTION_ID, null, DocumentAccessService.PRIVATE),
                doc("d2", COLLECTION_ID, null, DocumentAccessService.PRIVATE));
        when(collectionMapper.selectById(COLLECTION_ID)).thenReturn(
                collection(COLLECTION_ID, OWNER, DocumentAccessService.PRIVATE));
        when(aclMapper.selectList(any())).thenReturn(List.of(
                aclRow(DocumentAccessService.TARGET_COLLECTION, "5", DocumentAccessService.SUBJECT_USER, OTHER)));
        try (MockedStatic<Db> db = mockStatic(Db.class)) {
            service.syncOnAssign(null, movingOut);
            db.verify(() -> Db.saveBatch(anyCollection()));
        }
        // 文档旧 ACL 先清（两篇一次 in 删除）
        ArgumentCaptor<LambdaQueryWrapper<DocAclEntity>> deleteCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(aclMapper).delete(deleteCaptor.capture());
        assertTrue(paramsOf(deleteCaptor.getValue()).contains("d1"));
        assertTrue(paramsOf(deleteCaptor.getValue()).contains("d2"));
        verify(versionStamp).bump(null);
    }

    @Test
    void 归集目标集合被并发删除时不改文档可见范围_不放行为公开() {
        // 归集前已校验集合存在；这里模拟更新期间集合被并发删除（selectById 查不到）
        List<DocumentEntity> moving = List.of(
                doc("d1", null, null, DocumentAccessService.PRIVATE),
                doc("d2", null, null, DocumentAccessService.PUBLIC));
        when(collectionMapper.selectById(99L)).thenReturn(null);
        service.syncOnAssign(99L, moving);
        // 旧实现会把这些文档统一改成 PUBLIC（私有文档被放宽），现在必须一行都不更新
        verify(documentMapper, never()).update(any(), any());
        // 版本号照常失效：collection_id 已经变了，检索范围缓存要换 key
        verify(versionStamp).bump(99L);
        verify(versionStamp).bump(null);
    }

    @Test
    void 文档删除清理授权行并bump集合版本() {
        service.cleanupDocumentAcl("d1", COLLECTION_ID);
        ArgumentCaptor<LambdaQueryWrapper<DocAclEntity>> deleteCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(aclMapper).delete(deleteCaptor.capture());
        assertTrue(paramsOf(deleteCaptor.getValue()).contains("d1"));
        assertTrue(paramsOf(deleteCaptor.getValue()).contains(DocumentAccessService.TARGET_DOCUMENT));
        verify(versionStamp).bump(COLLECTION_ID);
    }

    // ==================== 授权主体目录 ====================

    @Test
    void 授权主体目录回显_无Provider返回空() {
        AclSubjectsView view = service.listAclSubjects();
        assertEquals(1, view.roles().size());
        assertEquals("编辑", view.roles().get(0).name());
        assertEquals(1, view.users().size());
        assertEquals("张三", view.users().get(0).displayName());

        when(directoryProvider.getIfAvailable()).thenReturn(null);
        AclSubjectsView empty = service.listAclSubjects();
        assertTrue(empty.roles().isEmpty());
        assertTrue(empty.users().isEmpty());
    }
}
