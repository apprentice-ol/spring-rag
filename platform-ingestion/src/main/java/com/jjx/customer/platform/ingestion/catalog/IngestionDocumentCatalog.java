package com.jjx.customer.platform.ingestion.catalog;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.jjx.customer.platform.document.AccessScope;
import com.jjx.customer.platform.document.DocumentCatalog;
import com.jjx.customer.platform.ingestion.acl.DocumentAccessService;
import com.jjx.customer.platform.ingestion.domain.entity.DocumentEntity;
import com.jjx.customer.platform.ingestion.mapper.DocumentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 文档目录实现：读 sa_document 的文档名（入库域持有文档表，编排层只取契约视图）。
 *
 * <p>按当前用户可见范围过滤（3b-1）：私有文档的名字与来源地址同样不能泄露给无权用户，
 * 编排层"先行对象"判定与引用溯源面板都只看得到权限内的文档。</p>
 */
@Component
@RequiredArgsConstructor
public class IngestionDocumentCatalog implements DocumentCatalog {

    private final DocumentMapper documentMapper;
    private final DocumentAccessService documentAccessService;

    @Override
    public List<String> allDocumentNames() {
        LambdaQueryWrapper<DocumentEntity> wrapper = scopeWrapper(
                Wrappers.lambdaQuery(DocumentEntity.class)
                        .select(DocumentEntity::getDocId, DocumentEntity::getName));
        if (wrapper == null) {
            return List.of();
        }
        return documentMapper.selectList(wrapper)
                .stream()
                .map(DocumentEntity::getName)
                .filter(Objects::nonNull)
                .toList();
    }

    @Override
    public Map<String, String> sourceLocations(List<String> docIds) {
        if (docIds == null || docIds.isEmpty()) {
            return Map.of();
        }
        LambdaQueryWrapper<DocumentEntity> wrapper = scopeWrapper(
                Wrappers.lambdaQuery(DocumentEntity.class)
                        .in(DocumentEntity::getDocId, docIds)
                        .select(DocumentEntity::getDocId, DocumentEntity::getSourceLocation));
        if (wrapper == null) {
            return Map.of();
        }
        return documentMapper.selectList(wrapper)
                .stream()
                .filter(d -> d.getSourceLocation() != null)
                .collect(Collectors.toMap(DocumentEntity::getDocId, DocumentEntity::getSourceLocation));
    }

    /**
     * 在既有查询上叠加当前用户可见范围（热路径批量判定，一次查库）。
     * 范围为 NONE 时返回 null（调用方直接空结果，不发 SQL）。
     */
    private LambdaQueryWrapper<DocumentEntity> scopeWrapper(LambdaQueryWrapper<DocumentEntity> wrapper) {
        AccessScope scope = documentAccessService.resolveCurrentUserScope();
        if (scope.isNone()) {
            return null;
        }
        if (scope.mode() == AccessScope.Mode.INCLUDE) {
            wrapper.in(DocumentEntity::getDocId, scope.docIds());
        } else if (scope.mode() == AccessScope.Mode.EXCLUDE) {
            wrapper.notIn(DocumentEntity::getDocId, scope.docIds());
        }
        return wrapper;
    }
}
