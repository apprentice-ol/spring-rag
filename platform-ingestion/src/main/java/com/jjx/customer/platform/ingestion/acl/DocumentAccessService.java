package com.jjx.customer.platform.ingestion.acl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.toolkit.Db;
import com.jjx.customer.platform.cache.DocumentVersionStamp;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.auth.RbacSubjectDirectory;
import com.jjx.customer.platform.common.exception.ClientException;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import com.jjx.customer.platform.document.AccessScope;
import com.jjx.customer.platform.document.DocumentAccessResolver;
import com.jjx.customer.platform.ingestion.acl.mapper.DocAclMapper;
import com.jjx.customer.platform.ingestion.collection.domain.entity.DocCollectionEntity;
import com.jjx.customer.platform.ingestion.collection.mapper.DocCollectionMapper;
import com.jjx.customer.platform.ingestion.domain.entity.DocumentEntity;
import com.jjx.customer.platform.ingestion.mapper.DocumentMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 文档可见范围与 ACL 核心服务（{@link DocumentAccessResolver} 的 ingestion 落地）。
 *
 * <p>可见模型：文件集与独立文档各有 visibility（PUBLIC / PRIVATE）；PRIVATE 目标按
 * 「{@code knowledge:document:read-all} 权限 → 属主 → sa_doc_acl 授权（角色 / 用户）」放行。
 * 集合内文档的可见性<b>跟随所属集合</b>判定（文档自身的 visibility 仅对独立文档生效），
 * 集合删除 / 归集时由 {@link #inheritCollectionVisibilityOnDelete} 与 {@link #syncOnAssign}
 * 把口径搬到文档上，避免删集合后私有文档悄悄变公开、或移出私有集合时意外失去授权。</p>
 *
 * <p>角色 / 用户解析经 {@link RbacSubjectDirectory}（{@code ObjectProvider} 弱注入），
 * platform-ingestion 不依赖 platform-auth；纯脚手架模式（-DscaffoldOnly）无 Provider 时
 * 视为空目录（无法映射角色 id，仅 USER 维度可命中授权）。</p>
 *
 * <p>性能口径：批量路径（{@link #resolveCurrentUserScope} / {@link #filterVisibleCollections}）
 * 全量元数据与 ACL 各查一次，逐篇判定在内存完成，严禁循环查库；可见数少用 INCLUDE、
 * 不可见数少用 EXCLUDE，让调用方 SQL IN 列表尽量短。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentAccessService implements DocumentAccessResolver {

    public static final String PUBLIC = "PUBLIC";
    public static final String PRIVATE = "PRIVATE";

    public static final String TARGET_COLLECTION = "COLLECTION";
    public static final String TARGET_DOCUMENT = "DOCUMENT";

    public static final String SUBJECT_ROLE = "ROLE";
    public static final String SUBJECT_USER = "USER";

    /** 全量放行权限码（步骤 2 落地，init.sql 种子） */
    private static final String PERM_READ_ALL = "knowledge:document:read-all";

    private final DocumentMapper documentMapper;
    private final DocCollectionMapper collectionMapper;
    private final DocAclMapper aclMapper;
    private final DocumentVersionStamp documentVersionStamp;
    private final ObjectProvider<RbacSubjectDirectory> subjectDirectoryProvider;

    // ==================== 规范化 ====================

    /**
     * 可见范围规范化：空 / 空白默认 PUBLIC，大写后仅允许 PUBLIC / PRIVATE。
     */
    public String normalizeVisibility(String raw) {
        if (raw == null || raw.isBlank()) {
            return PUBLIC;
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (PUBLIC.equals(value)) {
            return PUBLIC;
        }
        if (PRIVATE.equals(value)) {
            return PRIVATE;
        }
        throw new ClientException("非法的可见范围: " + raw + "（仅支持 PUBLIC / PRIVATE）");
    }

    /** 授权主体类型规范化：仅允许 ROLE / USER */
    private String normalizeSubjectType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ClientException("授权主体类型不能为空（ROLE / USER）");
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (SUBJECT_ROLE.equals(value) || SUBJECT_USER.equals(value)) {
            return value;
        }
        throw new ClientException("非法的授权主体类型: " + raw + "（仅支持 ROLE / USER）");
    }

    // ==================== 可见性判定 ====================

    @Override
    public AccessScope resolveCurrentUserScope() {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (hasReadAll(principal)) {
            return AccessScope.all();
        }
        // 全量元数据各查一次（只取判定所需列；逻辑删集合由 @TableLogic 自动过滤）
        List<DocumentEntity> docs = documentMapper.selectList(new LambdaQueryWrapper<DocumentEntity>()
                .select(DocumentEntity::getDocId, DocumentEntity::getCollectionId,
                        DocumentEntity::getOwnerUserId, DocumentEntity::getVisibility));
        if (docs.isEmpty()) {
            return AccessScope.all();
        }
        List<DocCollectionEntity> collections = collectionMapper.selectList(
                new LambdaQueryWrapper<DocCollectionEntity>()
                        .select(DocCollectionEntity::getId, DocCollectionEntity::getOwnerUserId,
                                DocCollectionEntity::getVisibility));

        boolean anyPrivateDoc = false;
        for (DocumentEntity doc : docs) {
            if (!isPublic(doc.getVisibility())) {
                anyPrivateDoc = true;
            }
        }
        boolean anyPrivateCollection = false;
        for (DocCollectionEntity collection : collections) {
            if (!isPublic(collection.getVisibility())) {
                anyPrivateCollection = true;
            }
        }
        if (!anyPrivateDoc && !anyPrivateCollection) {
            // 全库无 PRIVATE 数据：零 ACL 查询直接放行（绝大多数部署的热路径）
            return AccessScope.all();
        }

        String userId = userIdOf(principal);
        Set<String> roleIds = roleIdsOf(principal);
        List<DocAclEntity> aclRows = queryCurrentUserAcl(userId, roleIds);
        Set<String> grantedCollectionIds = new HashSet<>();
        Set<String> grantedDocIds = new HashSet<>();
        for (DocAclEntity row : aclRows) {
            if (TARGET_COLLECTION.equals(row.getTargetType())) {
                grantedCollectionIds.add(row.getTargetId());
            } else if (TARGET_DOCUMENT.equals(row.getTargetType())) {
                grantedDocIds.add(row.getTargetId());
            }
        }
        Map<Long, DocCollectionEntity> collectionsById = new HashMap<>();
        for (DocCollectionEntity collection : collections) {
            collectionsById.put(collection.getId(), collection);
        }

        List<String> visibleDocIds = new ArrayList<>();
        List<String> hiddenDocIds = new ArrayList<>();
        for (DocumentEntity doc : docs) {
            if (isDocVisible(doc, collectionsById, userId, grantedCollectionIds, grantedDocIds)) {
                visibleDocIds.add(doc.getDocId());
            } else {
                hiddenDocIds.add(doc.getDocId());
            }
        }
        if (hiddenDocIds.isEmpty()) {
            return AccessScope.all();
        }
        if (visibleDocIds.isEmpty()) {
            return AccessScope.none();
        }
        // 可见数少用 INCLUDE、不可见数少用 EXCLUDE，调用方的 IN 列表尽量短
        if (visibleDocIds.size() <= docs.size() / 2) {
            return AccessScope.include(visibleDocIds);
        }
        return AccessScope.exclude(hiddenDocIds);
    }

    /** 逐篇判定（批量上下文用：判定材料全部内存传入，不再查库） */
    private boolean isDocVisible(DocumentEntity doc, Map<Long, DocCollectionEntity> collectionsById,
                                 String userId, Set<String> grantedCollectionIds, Set<String> grantedDocIds) {
        if (doc.getCollectionId() != null) {
            // 集合内文档跟随集合判定；集合已删（未删集合查不到）按不可见处理
            DocCollectionEntity collection = collectionsById.get(doc.getCollectionId());
            if (collection == null) {
                return false;
            }
            if (isPublic(collection.getVisibility())) {
                return true;
            }
            if (userId != null && userId.equals(collection.getOwnerUserId())) {
                return true;
            }
            if (userId != null && userId.equals(doc.getOwnerUserId())) {
                return true;
            }
            return grantedCollectionIds.contains(String.valueOf(doc.getCollectionId()));
        }
        if (isPublic(doc.getVisibility())) {
            return true;
        }
        if (userId != null && userId.equals(doc.getOwnerUserId())) {
            return true;
        }
        return grantedDocIds.contains(doc.getDocId());
    }

    /** 单篇文档可见性判定（读接口用；查库次数与判定材料成正比，仅单篇路径使用） */
    public boolean canReadDocument(DocumentEntity doc) {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (hasReadAll(principal)) {
            return true;
        }
        if (doc.getCollectionId() != null) {
            DocCollectionEntity collection = collectionMapper.selectById(doc.getCollectionId());
            if (collection == null) {
                return false;
            }
            if (isPublic(collection.getVisibility())) {
                return true;
            }
            String userId = userIdOf(principal);
            if (userId != null && userId.equals(collection.getOwnerUserId())) {
                return true;
            }
            if (userId != null && userId.equals(doc.getOwnerUserId())) {
                return true;
            }
            return subjectAclHit(TARGET_COLLECTION, String.valueOf(doc.getCollectionId()),
                    userId, roleIdsOf(principal));
        }
        if (isPublic(doc.getVisibility())) {
            return true;
        }
        String userId = userIdOf(principal);
        if (userId != null && userId.equals(doc.getOwnerUserId())) {
            return true;
        }
        return subjectAclHit(TARGET_DOCUMENT, doc.getDocId(), userId, roleIdsOf(principal));
    }

    /** 按 docId 判定；不存在视为不可见 */
    public boolean canReadDocument(String docId) {
        DocumentEntity doc = documentMapper.selectOne(new LambdaQueryWrapper<DocumentEntity>()
                .eq(DocumentEntity::getDocId, docId));
        if (doc == null) {
            return false;
        }
        return canReadDocument(doc);
    }

    /** 读接口统一入口：不存在或不可见统一 404（不暴露"存在但无权"） */
    public DocumentEntity requireReadableDocument(String docId) {
        DocumentEntity doc = documentMapper.selectOne(new LambdaQueryWrapper<DocumentEntity>()
                .eq(DocumentEntity::getDocId, docId));
        if (doc == null || !canReadDocument(doc)) {
            throw new ResourceNotFoundException("文档不存在: " + docId);
        }
        return doc;
    }

    /** 文件集列表过滤：批量一次查当前用户的集合 ACL 行，内存过滤 */
    public List<DocCollectionEntity> filterVisibleCollections(List<DocCollectionEntity> all) {
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        AuthPrincipal principal = CurrentUserHolder.get();
        if (hasReadAll(principal)) {
            return all;
        }
        boolean anyPrivate = false;
        for (DocCollectionEntity collection : all) {
            if (!isPublic(collection.getVisibility())) {
                anyPrivate = true;
            }
        }
        if (!anyPrivate) {
            return all;
        }
        String userId = userIdOf(principal);
        Set<String> roleIds = roleIdsOf(principal);
        Set<String> grantedCollectionIds = new HashSet<>();
        for (DocAclEntity row : queryCurrentUserAcl(userId, roleIds)) {
            if (TARGET_COLLECTION.equals(row.getTargetType())) {
                grantedCollectionIds.add(row.getTargetId());
            }
        }
        List<DocCollectionEntity> visible = new ArrayList<>();
        for (DocCollectionEntity collection : all) {
            if (isPublic(collection.getVisibility())) {
                visible.add(collection);
            } else if (userId != null && userId.equals(collection.getOwnerUserId())) {
                visible.add(collection);
            } else if (grantedCollectionIds.contains(String.valueOf(collection.getId()))) {
                visible.add(collection);
            }
        }
        return visible;
    }

    // ==================== 可见范围读写 ====================

    public VisibilityView getCollectionVisibility(Long collectionId) {
        DocCollectionEntity collection = collectionMapper.selectById(collectionId);
        if (collection == null) {
            throw new ResourceNotFoundException("集合不存在: " + collectionId);
        }
        requireVisibilityManageable(collection.getOwnerUserId(), "集合", String.valueOf(collection.getId()));
        return toVisibilityView(collection.getVisibility(), TARGET_COLLECTION, String.valueOf(collection.getId()));
    }

    @Transactional
    public VisibilityView updateCollectionVisibility(Long collectionId, VisibilityUpdateRequest request) {
        DocCollectionEntity collection = collectionMapper.selectById(collectionId);
        if (collection == null) {
            throw new ResourceNotFoundException("集合不存在: " + collectionId);
        }
        requireVisibilityManageable(collection.getOwnerUserId(), "集合", String.valueOf(collection.getId()));
        String visibility = normalizeVisibility(request.visibility());
        collection.setVisibility(visibility);
        collectionMapper.updateById(collection);
        replaceTargetAcl(TARGET_COLLECTION, String.valueOf(collection.getId()), visibility, request.acl());
        // 集合内文档跟随集合：visibility 全量镜像（检索 / 列表过滤读文档口径）
        documentMapper.update(null, new LambdaUpdateWrapper<DocumentEntity>()
                .eq(DocumentEntity::getCollectionId, collection.getId())
                .set(DocumentEntity::getVisibility, visibility));
        documentVersionStamp.bump(collectionId);
        return toVisibilityView(visibility, TARGET_COLLECTION, String.valueOf(collection.getId()));
    }

    public VisibilityView getDocumentVisibility(String docId) {
        DocumentEntity doc = requireExistingDocument(docId);
        requireVisibilityManageable(doc.getOwnerUserId(), "文档", doc.getDocId());
        if (doc.getCollectionId() != null) {
            throw new ClientException("该文档属于文件集，请在对应文件集上设置可见范围");
        }
        return toVisibilityView(doc.getVisibility(), TARGET_DOCUMENT, doc.getDocId());
    }

    @Transactional
    public VisibilityView updateDocumentVisibility(String docId, VisibilityUpdateRequest request) {
        DocumentEntity doc = requireExistingDocument(docId);
        requireVisibilityManageable(doc.getOwnerUserId(), "文档", doc.getDocId());
        if (doc.getCollectionId() != null) {
            throw new ClientException("该文档属于文件集，请在对应文件集上设置可见范围");
        }
        String visibility = normalizeVisibility(request.visibility());
        doc.setVisibility(visibility);
        documentMapper.updateById(doc);
        replaceTargetAcl(TARGET_DOCUMENT, doc.getDocId(), visibility, request.acl());
        documentVersionStamp.bump(null);
        return toVisibilityView(visibility, TARGET_DOCUMENT, doc.getDocId());
    }

    /** 可选授权主体（前端可见范围编辑器的下拉数据源）；无 RbacSubjectDirectory 时返回空列表 */
    public AclSubjectsView listAclSubjects() {
        RbacSubjectDirectory directory = subjectDirectoryProvider.getIfAvailable();
        if (directory == null) {
            return new AclSubjectsView(List.of(), List.of());
        }
        List<AclSubjectsView.RoleItem> roles = new ArrayList<>();
        for (RbacSubjectDirectory.RoleSubject role : directory.listEnabledRoles()) {
            roles.add(new AclSubjectsView.RoleItem(role.id(), role.code(), role.name()));
        }
        List<AclSubjectsView.UserItem> users = new ArrayList<>();
        for (RbacSubjectDirectory.UserSubject user : directory.listEnabledUsers()) {
            String displayName = user.realName();
            if (displayName == null || displayName.isBlank()) {
                displayName = user.username();
            }
            users.add(new AclSubjectsView.UserItem(user.id(), user.username(), user.realName(), displayName));
        }
        return new AclSubjectsView(roles, users);
    }

    // ==================== 写操作属主校验 ====================

    /**
     * 文件集写操作（改名 / 删除 / 归集目标）的属主防越权校验：需 {@code knowledge:document:read-all}
     * 或为已登录属主本人，否则统一抛 404（不暴露他人集合的存在，也防止仅有 assign 权限的
     * 角色改动他人目标）。
     */
    public void requireCollectionManageable(DocCollectionEntity collection) {
        requireVisibilityManageable(collection.getOwnerUserId(), "集合", String.valueOf(collection.getId()));
    }

    /**
     * 文档写操作（删除 / 归集移动）的属主防越权校验：read-all、文档属主或所属集合属主放行，
     * 否则统一抛 404。归集场景是重点——防止无 read-all 用户把他人私有文档拉进公开集合曝光
     * （文档在集合里时跟随集合判定，集合属主与文档属主同权）。
     */
    public void requireDocumentManageable(DocumentEntity doc) {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (hasReadAll(principal)) {
            return;
        }
        String currentUserId = userIdOf(principal);
        if (currentUserId != null && Objects.equals(doc.getOwnerUserId(), currentUserId)) {
            return;
        }
        if (doc.getCollectionId() != null) {
            DocCollectionEntity collection = collectionMapper.selectById(doc.getCollectionId());
            if (collection != null && currentUserId != null
                    && Objects.equals(collection.getOwnerUserId(), currentUserId)) {
                return;
            }
        }
        throw new ResourceNotFoundException("文档不存在: " + doc.getDocId());
    }

    // ==================== 生命周期同步 ====================

    /**
     * 集合删除前调用：文档继承集合可见范围（owner 为空补集合 owner）；集合是 PRIVATE 时，
     * 集合的 ACL 行复制为每篇文档的 DOCUMENT ACL（避免删集合后私有文档变公开或丢授权），
     * 最后清集合自己的 ACL 行。
     */
    public void inheritCollectionVisibilityOnDelete(DocCollectionEntity collection, List<DocumentEntity> docs) {
        String visibility = normalizeVisibility(collection.getVisibility());
        // 两个批量 UPDATE 完成继承（可见范围全量镜像 + owner 回填），不逐文档写库
        documentMapper.update(null, new LambdaUpdateWrapper<DocumentEntity>()
                .eq(DocumentEntity::getCollectionId, collection.getId())
                .set(DocumentEntity::getVisibility, visibility));
        documentMapper.update(null, new LambdaUpdateWrapper<DocumentEntity>()
                .eq(DocumentEntity::getCollectionId, collection.getId())
                .and(w -> w.isNull(DocumentEntity::getOwnerUserId).or().eq(DocumentEntity::getOwnerUserId, ""))
                .set(DocumentEntity::getOwnerUserId, collection.getOwnerUserId()));
        if (PRIVATE.equals(visibility) && docs != null && !docs.isEmpty()) {
            List<String> docIds = new ArrayList<>();
            for (DocumentEntity doc : docs) {
                docIds.add(doc.getDocId());
            }
            // 先清这些文档的旧 DOCUMENT ACL（此前可能作为独立文档授权过）
            aclMapper.delete(new LambdaQueryWrapper<DocAclEntity>()
                    .eq(DocAclEntity::getTargetType, TARGET_DOCUMENT)
                    .in(DocAclEntity::getTargetId, docIds));
            List<DocAclEntity> collectionAcl = aclMapper.selectList(new LambdaQueryWrapper<DocAclEntity>()
                    .eq(DocAclEntity::getTargetType, TARGET_COLLECTION)
                    .eq(DocAclEntity::getTargetId, String.valueOf(collection.getId())));
            List<DocAclEntity> copies = new ArrayList<>();
            for (DocAclEntity source : collectionAcl) {
                for (String docId : docIds) {
                    DocAclEntity copy = new DocAclEntity();
                    copy.setTargetType(TARGET_DOCUMENT);
                    copy.setTargetId(docId);
                    copy.setSubjectType(source.getSubjectType());
                    copy.setSubjectId(source.getSubjectId());
                    copies.add(copy);
                }
            }
            if (!copies.isEmpty()) {
                Db.saveBatch(copies);
            }
        }
        // 集合即将删除：自己的授权行一并清理（PUBLIC / PRIVATE 都清，防脏行）
        aclMapper.delete(new LambdaQueryWrapper<DocAclEntity>()
                .eq(DocAclEntity::getTargetType, TARGET_COLLECTION)
                .eq(DocAclEntity::getTargetId, String.valueOf(collection.getId())));
        documentVersionStamp.bump(collection.getId());
        documentVersionStamp.bump(null);
    }

    /**
     * 归集 / 移出后的可见范围同步。
     *
     * <p>移入集合（targetCollectionId != null）：文档 visibility 改为目标集合的 visibility。目标集合在更新
     * 期间被并发删除时<b>不改</b>文档各自的可见范围——既不放宽成公开（私有文档不能因此暴露），也不收紧，
     * 属主或管理员可以重新归集或改成独立文档。移出集合（targetCollectionId == null）：保留原集合口径
     * （文档 visibility 已镜像集合值）；若原集合是 PRIVATE 且文档此前属于该集合，把集合 ACL 继承为文档 ACL——
     * 否则移出后文档虽仍标 PRIVATE 但授权行留在集合上，owner 之外的人将意外失去访问（或反之被误放行）。</p>
     *
     * <p>调用时机约定：affectedDocs 为更新 collection_id <b>之前</b>取出的实体（携带原集合）。</p>
     */
    public void syncOnAssign(Long targetCollectionId, List<DocumentEntity> affectedDocs) {
        if (affectedDocs == null || affectedDocs.isEmpty()) {
            return;
        }
        List<String> docIds = new ArrayList<>();
        for (DocumentEntity doc : affectedDocs) {
            docIds.add(doc.getDocId());
        }
        if (targetCollectionId != null) {
            DocCollectionEntity target = collectionMapper.selectById(targetCollectionId);
            if (target == null) {
                // 归集前已校验集合存在，走到这里说明更新期间集合被并发删除。旧实现按 PUBLIC 兜底，
                // 方向是放宽（私有文档会被公开），2026-12-04 终审指出后改为不动文档自己的可见范围
                log.warn("[DocAcl] 归集目标集合不存在，文档保持各自的可见范围: collectionId={}, docs={}",
                        targetCollectionId, docIds.size());
            } else {
                String visibility = normalizeVisibility(target.getVisibility());
                documentMapper.update(null, new LambdaUpdateWrapper<DocumentEntity>()
                        .in(DocumentEntity::getDocId, docIds)
                        .set(DocumentEntity::getVisibility, visibility));
            }
            documentVersionStamp.bump(targetCollectionId);
            documentVersionStamp.bump(null);
            return;
        }
        // 移出集合：按原集合分组处理 PRIVATE 继承（一次查库一组，不逐文档查）
        Map<Long, List<String>> privateCollectionDocIds = new HashMap<>();
        for (DocumentEntity doc : affectedDocs) {
            if (doc.getCollectionId() == null) {
                continue;
            }
            privateCollectionDocIds.computeIfAbsent(doc.getCollectionId(), k -> new ArrayList<>())
                    .add(doc.getDocId());
        }
        for (Map.Entry<Long, List<String>> entry : privateCollectionDocIds.entrySet()) {
            DocCollectionEntity former = collectionMapper.selectById(entry.getKey());
            if (former == null || !PRIVATE.equals(normalizeVisibility(former.getVisibility()))) {
                continue;
            }
            List<DocAclEntity> collectionAcl = aclMapper.selectList(new LambdaQueryWrapper<DocAclEntity>()
                    .eq(DocAclEntity::getTargetType, TARGET_COLLECTION)
                    .eq(DocAclEntity::getTargetId, String.valueOf(entry.getKey())));
            if (collectionAcl.isEmpty()) {
                continue;
            }
            aclMapper.delete(new LambdaQueryWrapper<DocAclEntity>()
                    .eq(DocAclEntity::getTargetType, TARGET_DOCUMENT)
                    .in(DocAclEntity::getTargetId, entry.getValue()));
            List<DocAclEntity> copies = new ArrayList<>();
            for (String docId : entry.getValue()) {
                for (DocAclEntity source : collectionAcl) {
                    DocAclEntity copy = new DocAclEntity();
                    copy.setTargetType(TARGET_DOCUMENT);
                    copy.setTargetId(docId);
                    copy.setSubjectType(source.getSubjectType());
                    copy.setSubjectId(source.getSubjectId());
                    copies.add(copy);
                }
            }
            if (!copies.isEmpty()) {
                Db.saveBatch(copies);
            }
        }
        documentVersionStamp.bump(null);
    }

    /** 文档删除时清理其 DOCUMENT ACL 行（ PUBLIC 也可能有残留行，统一删） */
    public void cleanupDocumentAcl(String docId, Long collectionId) {
        aclMapper.delete(new LambdaQueryWrapper<DocAclEntity>()
                .eq(DocAclEntity::getTargetType, TARGET_DOCUMENT)
                .eq(DocAclEntity::getTargetId, docId));
        documentVersionStamp.bump(collectionId);
    }

    // ==================== 内部 ====================

    /** 按目标替换授权行：整体先删后插；PUBLIC 清空即可（无需授权行） */
    private void replaceTargetAcl(String targetType, String targetId, String visibility,
                                  List<AclEntryInput> acl) {
        aclMapper.delete(new LambdaQueryWrapper<DocAclEntity>()
                .eq(DocAclEntity::getTargetType, targetType)
                .eq(DocAclEntity::getTargetId, targetId));
        if (PUBLIC.equals(visibility)) {
            return;
        }
        if (acl == null || acl.isEmpty()) {
            return;
        }
        // 去重（同主体重复提交只写一行，撞 UNIQUE 约束）
        Set<String> seen = new HashSet<>();
        for (AclEntryInput input : acl) {
            if (input == null) {
                continue;
            }
            String subjectType = normalizeSubjectType(input.subjectType());
            if (input.subjectId() == null || input.subjectId().isBlank()) {
                throw new ClientException("授权主体 id 不能为空");
            }
            String subjectId = input.subjectId().trim();
            if (!seen.add(subjectType + ":" + subjectId)) {
                continue;
            }
            DocAclEntity row = new DocAclEntity();
            row.setTargetType(targetType);
            row.setTargetId(targetId);
            row.setSubjectType(subjectType);
            row.setSubjectId(subjectId);
            aclMapper.insert(row);
        }
    }

    /** 目标可见范围 → 视图（PRIVATE 时查授权行并回显主体名） */
    private VisibilityView toVisibilityView(String visibility, String targetType, String targetId) {
        String normalized = normalizeVisibility(visibility);
        if (PUBLIC.equals(normalized)) {
            return new VisibilityView(PUBLIC, List.of());
        }
        List<DocAclEntity> rows = aclMapper.selectList(new LambdaQueryWrapper<DocAclEntity>()
                .eq(DocAclEntity::getTargetType, targetType)
                .eq(DocAclEntity::getTargetId, targetId));
        if (rows.isEmpty()) {
            return new VisibilityView(PRIVATE, List.of());
        }
        RbacSubjectDirectory directory = subjectDirectoryProvider.getIfAvailable();
        Set<String> roleIds = new HashSet<>();
        Set<String> userIds = new HashSet<>();
        for (DocAclEntity row : rows) {
            if (SUBJECT_ROLE.equals(row.getSubjectType())) {
                roleIds.add(row.getSubjectId());
            } else if (SUBJECT_USER.equals(row.getSubjectType())) {
                userIds.add(row.getSubjectId());
            }
        }
        Map<String, String> roleNames = Map.of();
        Map<String, String> userNames = Map.of();
        if (directory != null) {
            if (!roleIds.isEmpty()) {
                roleNames = directory.roleNamesByIds(roleIds);
            }
            if (!userIds.isEmpty()) {
                userNames = directory.userDisplayNamesByIds(userIds);
            }
        }
        List<AclEntryView> entries = new ArrayList<>();
        for (DocAclEntity row : rows) {
            String name = null;
            if (SUBJECT_ROLE.equals(row.getSubjectType())) {
                name = roleNames.get(row.getSubjectId());
            } else if (SUBJECT_USER.equals(row.getSubjectType())) {
                name = userNames.get(row.getSubjectId());
            }
            if (name == null || name.isBlank()) {
                name = row.getSubjectId();
            }
            entries.add(new AclEntryView(row.getSubjectType(), row.getSubjectId(), name));
        }
        return new VisibilityView(PRIVATE, entries);
    }

    /** 当前用户命中的 ACL 行（USER + ROLE 两维度一条查询；无身份零查询） */
    private List<DocAclEntity> queryCurrentUserAcl(String userId, Set<String> roleIds) {
        boolean hasUser = userId != null;
        boolean hasRoles = roleIds != null && !roleIds.isEmpty();
        if (!hasUser && !hasRoles) {
            return List.of();
        }
        LambdaQueryWrapper<DocAclEntity> wrapper = new LambdaQueryWrapper<>();
        if (hasUser && hasRoles) {
            wrapper.and(w -> w.eq(DocAclEntity::getSubjectType, SUBJECT_USER)
                            .eq(DocAclEntity::getSubjectId, userId))
                    .or(w -> w.eq(DocAclEntity::getSubjectType, SUBJECT_ROLE)
                            .in(DocAclEntity::getSubjectId, roleIds));
        } else if (hasUser) {
            wrapper.eq(DocAclEntity::getSubjectType, SUBJECT_USER)
                    .eq(DocAclEntity::getSubjectId, userId);
        } else {
            wrapper.eq(DocAclEntity::getSubjectType, SUBJECT_ROLE)
                    .in(DocAclEntity::getSubjectId, roleIds);
        }
        return aclMapper.selectList(wrapper);
    }

    /** 单目标 ACL 命中判定（单篇路径用；无身份零查询） */
    private boolean subjectAclHit(String targetType, String targetId, String userId, Set<String> roleIds) {
        boolean hasUser = userId != null;
        boolean hasRoles = roleIds != null && !roleIds.isEmpty();
        if (!hasUser && !hasRoles) {
            return false;
        }
        LambdaQueryWrapper<DocAclEntity> wrapper = new LambdaQueryWrapper<>();
        if (hasUser && hasRoles) {
            // 主体 OR 条件必须整体嵌在目标过滤之内：否则 ROLE 分支会命中其他目标的授权行（越权）
            wrapper.eq(DocAclEntity::getTargetType, targetType)
                    .eq(DocAclEntity::getTargetId, targetId)
                    .and(w -> w.and(u -> u.eq(DocAclEntity::getSubjectType, SUBJECT_USER)
                                    .eq(DocAclEntity::getSubjectId, userId))
                            .or(r -> r.eq(DocAclEntity::getSubjectType, SUBJECT_ROLE)
                                    .in(DocAclEntity::getSubjectId, roleIds)));
        } else if (hasUser) {
            wrapper.eq(DocAclEntity::getTargetType, targetType)
                    .eq(DocAclEntity::getTargetId, targetId)
                    .eq(DocAclEntity::getSubjectType, SUBJECT_USER)
                    .eq(DocAclEntity::getSubjectId, userId);
        } else {
            wrapper.eq(DocAclEntity::getTargetType, targetType)
                    .eq(DocAclEntity::getTargetId, targetId)
                    .eq(DocAclEntity::getSubjectType, SUBJECT_ROLE)
                    .in(DocAclEntity::getSubjectId, roleIds);
        }
        Long count = aclMapper.selectCount(wrapper);
        if (count == null) {
            return false;
        }
        return count > 0;
    }

    private static boolean hasReadAll(AuthPrincipal principal) {
        if (principal == null) {
            return false;
        }
        return principal.hasPermission(PERM_READ_ALL);
    }

    private static String userIdOf(AuthPrincipal principal) {
        if (principal == null) {
            return null;
        }
        return principal.userId();
    }

    /** 角色码 → 角色 id（经 SPI；无 Provider 或无角色时空集） */
    private Set<String> roleIdsOf(AuthPrincipal principal) {
        if (principal == null || principal.roles() == null || principal.roles().isEmpty()) {
            return Set.of();
        }
        RbacSubjectDirectory directory = subjectDirectoryProvider.getIfAvailable();
        if (directory == null) {
            return Set.of();
        }
        return directory.roleIdsByCodes(principal.roles());
    }

    /** visibility 的宽松 PUBLIC 判定：null / 空白 / 大小写漂移都按 PUBLIC 处理（数据兜底，不抛异常） */
    private static boolean isPublic(String visibility) {
        if (visibility == null || visibility.isBlank()) {
            return true;
        }
        return PUBLIC.equals(visibility.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * 属主防越权校验：仅拥有 read-all 权限或目标属主本人放行，否则统一抛 404
     * （不暴露他人私有文档/文件集的存在，并防止仅有 assign 权限的角色为他人目标自我授权）。
     */
    private void requireVisibilityManageable(String ownerUserId, String targetLabel, String targetId) {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (hasReadAll(principal)) {
            return;
        }
        String currentUserId = userIdOf(principal);
        if (currentUserId != null && Objects.equals(ownerUserId, currentUserId)) {
            return;
        }
        throw new ResourceNotFoundException(targetLabel + "不存在: " + targetId);
    }

    private DocumentEntity requireExistingDocument(String docId) {
        DocumentEntity doc = documentMapper.selectOne(new LambdaQueryWrapper<DocumentEntity>()
                .eq(DocumentEntity::getDocId, docId));
        if (doc == null) {
            throw new ResourceNotFoundException("文档不存在: " + docId);
        }
        return doc;
    }
}
