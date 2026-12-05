package com.jjx.customer.platform.knowledge.retrieval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.common.util.TextPreviews;
import com.jjx.customer.platform.document.AccessScope;
import com.pgvector.PGvector;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.jjx.ai.llmobservability.observation.annotation.TelemetryStep;
import org.springframework.transaction.annotation.Transactional;

/**
 * 向量检索通道（直接 JDBC pgvector 版，查询走 halfvec 表达式）。
 *
 * <p>手动 embed query → 拼 pgvector halfvec 余弦距离 SQL（{@code embedding::halfvec(N) <=> ?::halfvec}）
 * → 返回 RetrievedChunk。不再使用 Spring AI {@code VectorStore} 抽象，从而独立控制 content 与 embedding 两列。 </p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VectorSearchChannel implements SearchChannel {

    /**
     * 向量查询超时（秒）——**这是"通道存亡"开关，不是性能旋钮**：
     * 超时会让整条向量通道失败（只剩关键词，检索质量断崖式下降），而不是"变慢"。
     * 2026-09-20 服务器实测：内存吃紧时一次 HNSW 查询读盘 7.6s，撞上原来的 8s 硬编码 → 通道整条挂掉。
     * 机器慢就放宽，宁可慢也不要通道消失。
     */
    @Value("${rag.search.channels.vector.query-timeout-seconds:30}")
    private int queryTimeoutSeconds;

    /**
     * HNSW 检索宽度：越大召回越全，**单次查询摸的索引页也越多**。
     * 内存受限的机器（索引装不进缓存、页要从磁盘读）调小它是最直接的降 I/O 手段：
     * ef=200 约摸 2800 页，ef=64 约 900 页。代价是召回略降，由多通道 RRF 兜底。
     */
    @Value("${rag.search.channels.vector.ef-search:200}")
    private int efSearch;

    /**
     * 精确 KNN 的行数门槛：过滤后行数不超过它时走精确 KNN（先按过滤表达式索引取子集再精确排序），
     * 超过（或不过滤）走 HNSW；≤0 表示始终走 HNSW。
     * 2026-12-03 开发库实测（2 万条语料）：小范围（499 行）精确 KNN 13~19ms，
     * HNSW 迭代扫描要翻遍整个图 108~163ms——小范围上精确反而快得多。
     */
    @Value("${rag.search.channels.vector.exact-knn-max-rows:3000}")
    private int exactKnnMaxRows;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final QueryEmbedder queryEmbedder;

    @Override
    public String getName() {
        return "vector";
    }

    @Override
    public SearchChannelType getType() {
        return SearchChannelType.VECTOR;
    }

    @Override
    public boolean isEnabled(SearchContext context) {
        return true;
    }

    /**
     * 一次查询的产出：候选行 + 本次走的执行策略（供日志）。
     */
    private record QueryOutcome(List<RetrievedChunk> rows, boolean exact, int matchedRows) {
    }

    @Override
    @Transactional(readOnly = true)
    @TelemetryStep("rag.channel")
    public SearchChannelResult search(SearchContext context) {
        long t0 = System.currentTimeMillis();

        AccessScope scope = context.getAccessScope();
        if (scope != null && scope.isNone()) {
            return SearchChannelResult.builder()
                    .channelType(SearchChannelType.VECTOR)
                    .channelName(getName())
                    .chunks(List.of())
                    .latencyMs(System.currentTimeMillis() - t0)
                    .build();
        }
        if (scope != null && scope.mode() == AccessScope.Mode.INCLUDE && scope.docIds().isEmpty()) {
            return SearchChannelResult.builder()
                    .channelType(SearchChannelType.VECTOR)
                    .channelName(getName())
                    .chunks(List.of())
                    .latencyMs(System.currentTimeMillis() - t0)
                    .build();
        }

        String query;
        if (context.getRewrittenQuery() != null) {
            query = context.getRewrittenQuery();
        } else {
            query = context.getQuery();
        }

        int topK;
        if (context.getBudget() != null) {
            topK = context.getBudget().getRecallBudget();
        } else {
            topK = context.getTopK();
        }

        double threshold = context.getThreshold();

        // embed query（QueryEmbedder 统一收口：Redis 缓存 + 超时保护，与语义缓存共享）
        float[] queryVector;
        try {
            queryVector = queryEmbedder.embed(query);
        } catch (Exception e) {
            log.warn("[VectorSearch] embedding failed, vector channel returns empty: {}", e.getMessage());
            return SearchChannelResult.builder()
                    .channelType(SearchChannelType.VECTOR)
                    .channelName(getName())
                    .chunks(List.of())
                    .latencyMs(System.currentTimeMillis() - t0)
                    .build();
        }

        // 索引与策略的对应关系（2026-12-03 开发库实测，2 万条 1024 维语料）：
        //
        // 为什么换 halfvec 表达式索引：float4 索引 171MB，容器默认 shared_buffers 只有 128MB 装不下，
        // 冷查询逐页读盘；halfvec 索引 54MB（约 1/3）整个装得下，召回持平
        // （ef_search=200：3 条查询 58/57/59 vs 55/58/59，各 60 条上限）。查询写
        // embedding::halfvec(维度) <=> ?::halfvec 才能命中表达式索引，表达式必须与建索引一字不差。
        //
        // 为什么按"过滤后行数"选策略（带 LIMIT 的行数统计热 0.2~2ms、冷 ≤9ms）：
        // - 全库/大范围 HNSW（halfvec，ef_search=200）热 6~7ms；按文件集过滤（20,202 行）钉住 HNSW 6~8ms。
        //   若让规划器自己选，它会走 "b-tree 索引取全集 + 精确排序" 0.6~1.1s——只关 enable_seqscan 不够，
        //   还必须关 enable_bitmapscan 和 enable_sort。
        // - 小范围（499 行）精确 KNN 13~19ms；HNSW 迭代扫描要翻遍整个图，108~163ms。
        //
        // 各 GUC 的作用：
        // - plan_cache_mode=force_custom_plan：同一句 SQL 会在 exact / hnsw 两套规划器设置下执行，
        //   每次按当前设置重新规划，避免复用缓存的预备语句计划（第一次的计划被带进另一套设置里）。
        // - enable_seqscan=off（有过滤时）：行数统计与取子集走 metadata 表达式索引，
        //   大子集上顺序扫描要读完整张表。
        // - enable_indexscan=off（exact 路径）：关掉 HNSW 索引扫描，规划器只剩"过滤索引取子集 + 精确排序"。
        // - enable_bitmapscan / enable_sort=off（hnsw 路径）：与 enable_seqscan 一起压掉规划器的退路，
        //   钉死 HNSW 路径（避免大过滤集上退回 b-tree+sort）。
        // - hnsw.ef_search / hnsw.iterative_scan：检索宽度与宽松排序；默认 ef 偏小 + strict_order 会产生
        //   "召回悬崖"——漏掉语义稍远但内容命中的步骤块，剩下 cosine 分高但泛泛的概述块。
        //
        // GUC 是会话级：SET 与 SELECT 必须落在同一条连接上（分开 execute 可能各借不同池连接，
        // 既可能 GUC 未生效、又污染归还池后的随机会话），查询结束 finally 复位避免残留。
        // （SET LOCAL 对 iterative_scan 在部分 pgvector 版本不生效，故用 SET + RESET。）
        Long collectionId = context.getCollectionId();
        Set<String> restrictedDocIds = context.getRestrictedDocIds();

        String dim = String.valueOf(queryVector.length);
        // pgvector 文本格式绑定 String + ?::halfvec：text/varchar 绑定已实测能走上表达式索引
        String vectorText = new PGvector(queryVector).toString();

        StringBuilder whereSql = new StringBuilder();
        List<Object> whereParams = new ArrayList<>();
        if (collectionId != null) {
            whereSql.append("metadata->>'collection_id' = ?");
            whereParams.add(String.valueOf(collectionId));
        }
        if (restrictedDocIds != null && !restrictedDocIds.isEmpty()) {
            if (whereSql.length() > 0) {
                whereSql.append(" AND ");
            }
            whereSql.append("metadata->>'doc_id' IN (")
                    .append(String.join(",", Collections.nCopies(restrictedDocIds.size(), "?")))
                    .append(")");
            whereParams.addAll(restrictedDocIds);
        }
        if (scope != null && scope.mode() == AccessScope.Mode.INCLUDE) {
            if (whereSql.length() > 0) {
                whereSql.append(" AND ");
            }
            whereSql.append("metadata->>'doc_id' IN (")
                    .append(String.join(",", Collections.nCopies(scope.docIds().size(), "?")))
                    .append(")");
            whereParams.addAll(scope.docIds());
        } else if (scope != null && scope.mode() == AccessScope.Mode.EXCLUDE && !scope.docIds().isEmpty()) {
            if (whereSql.length() > 0) {
                whereSql.append(" AND ");
            }
            whereSql.append("metadata->>'doc_id' NOT IN (")
                    .append(String.join(",", Collections.nCopies(scope.docIds().size(), "?")))
                    .append(")");
            whereParams.addAll(scope.docIds());
        }
        boolean filtered = whereSql.length() > 0;

        StringBuilder sql = new StringBuilder("SELECT content, metadata, 1 - (embedding::halfvec(")
                .append(dim).append(") <=> ?::halfvec) AS similarity FROM spring_ai_store_vector");
        if (filtered) {
            sql.append(" WHERE ").append(whereSql);
        }
        sql.append(" ORDER BY embedding::halfvec(").append(dim).append(") <=> ?::halfvec LIMIT ?");
        List<Object> sqlParams = new ArrayList<>();
        sqlParams.add(vectorText);
        sqlParams.addAll(whereParams);
        sqlParams.add(vectorText);
        sqlParams.add(topK);

        String countSql = "SELECT count(*) FROM (SELECT 1 FROM spring_ai_store_vector WHERE "
                + whereSql + " LIMIT ?) t";

        QueryOutcome outcome = jdbcTemplate.execute((ConnectionCallback<QueryOutcome>) conn -> {
            int matchedRows = -1;
            boolean exact = false;
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(queryTimeoutSeconds);
                st.execute("SET plan_cache_mode = force_custom_plan");
                if (filtered) {
                    st.execute("SET enable_seqscan = off");
                }
            }
            try {
                if (filtered) {
                    // 带 LIMIT 的行数统计：超过 exactKnnMaxRows+1 就能判定走 HNSW，不必数全量
                    try (PreparedStatement ps = conn.prepareStatement(countSql)) {
                        ps.setQueryTimeout(queryTimeoutSeconds);
                        for (int i = 0; i < whereParams.size(); i++) {
                            ps.setObject(i + 1, whereParams.get(i));
                        }
                        ps.setInt(whereParams.size() + 1, exactKnnMaxRows + 1);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                matchedRows = rs.getInt(1);
                            }
                        }
                    }
                    exact = exactKnnMaxRows > 0 && matchedRows <= exactKnnMaxRows;
                }
                try (Statement st = conn.createStatement()) {
                    st.setQueryTimeout(queryTimeoutSeconds);
                    if (exact) {
                        st.execute("SET enable_indexscan = off");
                    } else {
                        st.execute("SET hnsw.ef_search = " + efSearch);
                        st.execute("SET hnsw.iterative_scan = relaxed_order");
                        st.execute("SET enable_seqscan = off");
                        st.execute("SET enable_bitmapscan = off");
                        st.execute("SET enable_sort = off");
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                    ps.setQueryTimeout(queryTimeoutSeconds);
                    for (int i = 0; i < sqlParams.size(); i++) {
                        ps.setObject(i + 1, sqlParams.get(i));
                    }
                    try (ResultSet rs = ps.executeQuery()) {
                        List<RetrievedChunk> rows = new ArrayList<>();
                        while (rs.next()) {
                            rows.add(mapRow(rs));
                        }
                        return new QueryOutcome(rows, exact, matchedRows);
                    }
                }
            } finally {
                // 归还连接池前复位（RESET 未设置过的 GUC 是无害 no-op），GUC 不泄漏给后续无关查询
                try (Statement st = conn.createStatement()) {
                    st.execute("RESET plan_cache_mode");
                    st.execute("RESET enable_seqscan");
                    st.execute("RESET enable_indexscan");
                    st.execute("RESET enable_bitmapscan");
                    st.execute("RESET enable_sort");
                    st.execute("RESET hnsw.ef_search");
                    st.execute("RESET hnsw.iterative_scan");
                } catch (SQLException e) {
                    log.debug("[向量检索] RESET GUC 失败（忽略）: {}", e.getMessage());
                }
            }
        });

        // 阈值过滤移到 Java 侧：取回结果已按相似度降序，过滤不破坏顺序
        List<RetrievedChunk> chunks = outcome.rows().stream()
                .filter(c -> c.getOriginalScore() != null && c.getOriginalScore() >= threshold)
                .toList();

        String strategy;
        if (outcome.exact()) {
            strategy = "exact(命中=" + outcome.matchedRows() + "行)";
        } else {
            strategy = "hnsw";
        }
        long elapsed = System.currentTimeMillis() - t0;
        log.info("[向量检索] query=\"{}\", topK={}, 策略={}, 阈值={}, 候选={}条, 过阈后={}条, 耗时={}ms",
                query, topK, strategy, threshold, outcome.rows().size(), chunks.size(), elapsed);
        if (!chunks.isEmpty()) {
            for (int i = 0; i < Math.min(chunks.size(), 5); i++) {
                RetrievedChunk c = chunks.get(i);
                log.info("[向量检索]   #{} 得分={} 预览=\"{}\"",
                        i + 1, c.getScore(), TextPreviews.truncate(c.getContent(), 80));
            }
            if (chunks.size() > 5) {
                log.info("[向量检索]   ... 还有 {} 条", chunks.size() - 5);
            }
        }

        return SearchChannelResult.builder()
                .channelType(SearchChannelType.VECTOR)
                .channelName(getName())
                .chunks(chunks)
                .latencyMs(elapsed)
                .build();
    }

    /** 行 → RetrievedChunk（metadata JSON 容错解析，失败按空元数据继续） */
    private RetrievedChunk mapRow(ResultSet rs) throws SQLException {
        String content = rs.getString("content");
        double score = rs.getDouble("similarity");
        String metaJson = rs.getString("metadata");
        Map<String, Object> meta;
        try {
            meta = objectMapper.readValue(metaJson, new TypeReference<Map<String, Object>>() {});
        } catch (IOException e) {
            log.warn("[向量检索] 解析 metadata JSON 失败: {}", e.getMessage());
            meta = Map.of();
        }
        RetrievedChunk c = new RetrievedChunk(content, score, meta, SearchChannelType.VECTOR);
        c.setOriginalScore(score);
        return c;
    }
}
