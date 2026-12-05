package com.jjx.customer.platform.ingestion.collection.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.exception.ClientException;
import com.jjx.customer.platform.ingestion.acl.DocumentAccessService;
import com.jjx.customer.platform.ingestion.collection.domain.entity.DocCollectionEntity;
import com.jjx.customer.platform.ingestion.collection.mapper.DocCollectionMapper;
import com.jjx.customer.platform.ingestion.collection.service.DocCollectionService;
import com.jjx.customer.platform.ingestion.domain.entity.DocumentEntity;
import com.jjx.customer.platform.ingestion.mapper.DocumentMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 文档集合服务实现。
 *
 * <p>docCount 不用冗余列，list 时用 {@code SELECT collection_id, COUNT(*) FROM sa_document GROUP BY
 * collection_id} 聚合回填，避免并发计数漂移（参照评测模块 addItems 的非原子 read-modify-write 反例）。</p>
 *
 * <p>可见范围口径：建集合写属主与默认 PUBLIC；列表按当前用户过滤可见集合；删除前把集合的
 * 可见范围与 ACL 继承给文档（私有集合的文档不能在删集合后悄悄变公开）；归集 / 移出后同步
 * 文档可见范围（3b-1）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocCollectionServiceImpl implements DocCollectionService {

    private final DocCollectionMapper collectionMapper;
    private final DocumentMapper documentMapper;
    private final DocumentAccessService documentAccessService;
    private final JdbcTemplate jdbcTemplate;

    /** 向量表名（与 spring.ai.vectorstore.pgvector.table-name 同源，避免硬编码漂移） */
    @Value("${spring.ai.vectorstore.pgvector.table-name:spring_ai_store_vector}")
    private String vectorTable;

    @Override
    @Transactional
    public Long create(String name, String description) {
        if (!StringUtils.hasText(name)) {
            throw new ClientException("集合名称不能为空");
        }
        DocCollectionEntity c = new DocCollectionEntity();
        c.setName(name.trim());
        c.setDescription(description);
        c.setOwnerUserId(resolveOwnerUserId());
        c.setVisibility(DocumentAccessService.PUBLIC);
        try {
            collectionMapper.insert(c);
        } catch (DuplicateKeyException e) {
            throw new ClientException("集合名称已存在: " + name);
        }
        return c.getId();
    }

    @Override
    @Transactional
    public Long ensureCollection(String name, String description) {
        if (!StringUtils.hasText(name)) {
            throw new ClientException("集合名称不能为空");
        }
        String trimmed = name.trim();
        DocCollectionEntity existing = collectionMapper.selectOne(new LambdaQueryWrapper<DocCollectionEntity>()
                .eq(DocCollectionEntity::getName, trimmed));
        if (existing != null) {
            return existing.getId();
        }
        DocCollectionEntity c = new DocCollectionEntity();
        c.setName(trimmed);
        c.setDescription(description);
        c.setOwnerUserId(resolveOwnerUserId());
        c.setVisibility(DocumentAccessService.PUBLIC);
        try {
            collectionMapper.insert(c);
            return c.getId();
        } catch (DuplicateKeyException e) {
            // 并发首建同名集合：另一请求已建，重查复用
            return collectionMapper.selectOne(new LambdaQueryWrapper<DocCollectionEntity>()
                            .eq(DocCollectionEntity::getName, trimmed))
                    .getId();
        }
    }

    @Override
    public String requireCollection(Long id) {
        if (id == null) {
            throw new ClientException("集合 ID 不能为空");
        }
        DocCollectionEntity c = collectionMapper.selectById(id);
        if (c == null) {
            throw new ClientException("目标集合不存在: " + id);
        }
        return c.getName();
    }

    @Override
    public List<DocCollectionEntity> list() {
        List<DocCollectionEntity> list = documentAccessService.filterVisibleCollections(
                collectionMapper.selectList(new LambdaQueryWrapper<DocCollectionEntity>()
                        .orderByDesc(DocCollectionEntity::getId)));
        if (!list.isEmpty()) {
            Map<Long, Integer> counts = countByCollection();
            for (DocCollectionEntity c : list) {
                c.setDocCount(counts.getOrDefault(c.getId(), 0));
            }
        }
        return list;
    }

    /** 聚合各集合文档数：collection_id → count */
    private Map<Long, Integer> countByCollection() {
        Map<Long, Integer> counts = new HashMap<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT collection_id, COUNT(*) AS c FROM sa_document GROUP BY collection_id");
        for (Map<String, Object> row : rows) {
            Object cid = row.get("collection_id");
            if (cid != null) {
                counts.put(((Number) cid).longValue(), ((Number) row.get("c")).intValue());
            }
        }
        return counts;
    }

    @Override
    @Transactional
    public void update(Long id, String name, String description) {
        DocCollectionEntity c = collectionMapper.selectById(id);
        if (c == null) {
            throw new ClientException("集合不存在: " + id);
        }
        // 非 read-all 的非属主一律 404：改名/描述也是写操作，不能只有 assign 权限就动他人集合
        documentAccessService.requireCollectionManageable(c);
        if (StringUtils.hasText(name)) {
            c.setName(name.trim());
        }
        if (description != null) {
            c.setDescription(description);
        }
        try {
            collectionMapper.updateById(c);
        } catch (DuplicateKeyException e) {
            throw new ClientException("集合名称已存在: " + name);
        }
    }

    @Override
    @Transactional
    public int delete(Long id) {
        DocCollectionEntity c = collectionMapper.selectById(id);
        if (c == null) {
            throw new ClientException("集合不存在: " + id);
        }
        // 非 read-all 的非属主一律 404：删集合同样是写操作，不能只有 assign 权限就动他人集合
        documentAccessService.requireCollectionManageable(c);
        // 解绑前先取文档快照：可见范围 / ACL 继承按"文档此前属于该集合"的口径计算，
        // 绝不能先解绑（否则私有集合的文档在删集合后会以独立文档身份悄悄变公开）
        List<DocumentEntity> docs = documentMapper.selectList(new LambdaQueryWrapper<DocumentEntity>()
                .eq(DocumentEntity::getCollectionId, id));
        documentAccessService.inheritCollectionVisibilityOnDelete(c, docs);
        // 解绑文档：collection_id 置 null，文档变独立文件（不删文档、不动向量）
        int unlinked = documentMapper.update(null, new LambdaUpdateWrapper<DocumentEntity>()
                .eq(DocumentEntity::getCollectionId, id)
                .set(DocumentEntity::getCollectionId, null));
        collectionMapper.deleteById(id);
        log.info("[Collection] 删除集合: id={}, name={}, 解绑文档={}", id, c.getName(), unlinked);
        return unlinked;
    }

    @Override
    @Transactional
    public int assign(Long collectionId, List<String> docIds) {
        if (docIds == null || docIds.isEmpty()) {
            throw new ClientException("docIds 不能为空");
        }
        if (collectionId != null) {
            DocCollectionEntity target = collectionMapper.selectById(collectionId);
            if (target == null) {
                throw new ClientException("目标集合不存在: " + collectionId);
            }
            documentAccessService.requireCollectionManageable(target);
        }
        // 更新前取快照：syncOnAssign 需要文档的"原集合"归属（更新后 collection_id 已是新值）
        List<DocumentEntity> affectedDocs = documentMapper.selectList(new LambdaQueryWrapper<DocumentEntity>()
                .in(DocumentEntity::getDocId, docIds));
        // 归集前逐篇校验属主：无 read-all 的用户不得挪动他人文档（防他人私有文档被拉进公开集合曝光）
        for (DocumentEntity affectedDoc : affectedDocs) {
            documentAccessService.requireDocumentManageable(affectedDoc);
        }
        int updated = documentMapper.update(null, new LambdaUpdateWrapper<DocumentEntity>()
                .in(DocumentEntity::getDocId, docIds)
                .set(DocumentEntity::getCollectionId, collectionId));
        syncVectorCollectionMetadata(collectionId, docIds);
        documentAccessService.syncOnAssign(collectionId, affectedDocs);
        log.info("[Collection] 归集: collectionId={}, docIds={}, 更新={}", collectionId, docIds.size(), updated);
        return updated;
    }

    /** 建集合属主：当前登录用户，无登录态（导入器等程序化调用）兜底 local-admin */
    private String resolveOwnerUserId() {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (principal != null && StringUtils.hasText(principal.userId())) {
            return principal.userId();
        }
        return "local-admin";
    }

    /**
     * 归集时同步向量表 metadata 的 collection_id。
     * <p>检索过滤读的是向量 metadata（{@code metadata->>'collection_id'}），而归集此前只改 sa_document——
     * 两边错位后，按集合隔离的检索（评测 resolveCollection / 查询 collectionId 过滤）会限定到一个空集，
     * 全部 0 召回（服务器实际踩过：LiveRAG 导入时无集合，归集 1 后向量 metadata 仍为空）。
     * collectionId=null（移出集合）时从 metadata 删除该键（{@code json - text} 在 json/jsonb 上都合法）。</p>
     *
     * <p>真实库的 metadata 列是 json（Spring AI 建表默认值，非 jsonb）：jsonb_set 只收 jsonb 参数，
     * 必须 {@code metadata::jsonb} 进、结果 {@code ::json} 出（json→jsonb 没有隐式 cast，函数实参不转换）。
     * 这里不能吞异常——PostgreSQL 事务内一条语句失败后整个事务即废，后续 COMMIT 实际是回滚，
     * 之前 try/catch 只打日志的做法把失败推迟成「接口 200、库里什么都没改」的静默回滚，
     * 还留下 sa_document 与向量 collection_id 的错位数据；现在让异常抛出，assign 整体回滚，
     * 用户直接看到归集失败，两边数据保持一致。</p>
     */
    private void syncVectorCollectionMetadata(Long collectionId, List<String> docIds) {
        String placeholders = String.join(",", java.util.Collections.nCopies(docIds.size(), "?"));
        // 参数顺序必须与 SQL 占位符出现顺序一致：归集分支 SET 里 to_jsonb(?) 是 collectionId，
        // WHERE IN (?,?,...) 才是 docIds——此前 docIds 先进列表、collectionId 后补，实际绑成了
        // to_jsonb(docId) + IN (collectionId)，永远匹配 0 行还不报错（真实库踩过：归集返回
        // 200 但向量 metadata->>'collection_id' 一直是空）。
        List<Object> params = new java.util.ArrayList<>();
        String sql;
        if (collectionId != null) {
            sql = "UPDATE " + vectorTable
                    + " SET metadata = jsonb_set(metadata::jsonb, '{collection_id}', to_jsonb(?::text))::json "
                    + "WHERE metadata->>'doc_id' IN (" + placeholders + ")";
            params.add(String.valueOf(collectionId));
            params.addAll(docIds);
        } else {
            sql = "UPDATE " + vectorTable + " SET metadata = metadata - 'collection_id' "
                    + "WHERE metadata->>'doc_id' IN (" + placeholders + ")";
            params.addAll(docIds);
        }
        int synced = jdbcTemplate.update(sql, params.toArray());
        log.info("[Collection] 向量 metadata 同步: collectionId={}, 同步向量 {} 条", collectionId, synced);
    }
}
