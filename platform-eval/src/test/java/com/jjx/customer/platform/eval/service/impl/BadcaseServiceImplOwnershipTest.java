package com.jjx.customer.platform.eval.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.exception.ClientException;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import com.jjx.customer.platform.config.properties.ChatProperties;
import com.jjx.customer.platform.conversation.ConversationOwnership;
import com.jjx.customer.platform.eval.config.EvalProperties;
import com.jjx.customer.platform.eval.dao.entity.EvalItemEntity;
import com.jjx.customer.platform.eval.dao.mapper.EvalDatasetMapper;
import com.jjx.customer.platform.eval.dao.mapper.EvalItemMapper;
import com.jjx.customer.platform.eval.domain.BadcaseCollectRequest;
import com.jjx.customer.platform.eval.badcase.BadcaseEvidenceProvider;
import com.jjx.customer.platform.eval.service.BadcaseService;
import com.jjx.customer.platform.knowledge.retrieval.RetrievalEngine;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * badcase 反馈的会话隔离单测（步骤 3a）：collect / feedbackFlags 按归属判权，
 * 以及无 {@link ConversationOwnership} 实现（-DscaffoldOnly 纯脚手架模式）时的兼容。
 *
 * <p>协作方全 mock，只验证归属校验的触发条件与触发后的行为；归集本身的规则归因
 * 由 {@code BadcaseTriageRulesTest} 覆盖，这里不重复。</p>
 */
class BadcaseServiceImplOwnershipTest {

    private ObjectProvider<BadcaseEvidenceProvider> evidenceProviders;
    private EvalItemMapper itemMapper;
    private EvalDatasetMapper datasetMapper;
    private RetrievalEngine retrievalEngine;
    private JdbcTemplate jdbcTemplate;
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ConversationOwnership> ownershipProvider = mock(ObjectProvider.class);

    private BadcaseService service;

    @BeforeEach
    void setUp() {
        // 脱离 MyBatis 运行时 LambdaQueryWrapper 的 select 需要实体的 TableInfo 缓存（幂等），
        // 同 platform-auth 的 RbacMapperTestSupport 口径
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                EvalItemEntity.class);
        evidenceProviders = mock(ObjectProvider.class);
        itemMapper = mock(EvalItemMapper.class);
        datasetMapper = mock(EvalDatasetMapper.class);
        retrievalEngine = mock(RetrievalEngine.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        // objectMapper 用真实实例：feedbackFlags 要解析 origin_ref JSON，真实解析才能暴露字段名改动
        service = new BadcaseServiceImpl(evidenceProviders, mock(EvalProperties.class), itemMapper,
                datasetMapper, new ObjectMapper(), retrievalEngine, mock(ChatProperties.class),
                mock(com.jjx.customer.platform.config.prompt.PromptStore.class), jdbcTemplate,
                ownershipProvider);
    }

    @AfterEach
    void tearDown() {
        CurrentUserHolder.clear();
    }

    private void login(String userId, String... permissions) {
        CurrentUserHolder.set(new AuthPrincipal(userId, userId, userId, Set.of("USER"), Set.of(permissions)));
    }

    private ConversationOwnership ownership;

    /** 配置一个会话归属判权实现（默认什么都不拦截，行为用 Mockito.verify 断言）。 */
    private ConversationOwnership ownershipThatThrows() {
        ConversationOwnership ownership = mock(ConversationOwnership.class);
        doThrow(new ResourceNotFoundException("消息不存在: 1"))
                .when(ownership).requireMessageReadable(any());
        when(ownershipProvider.getIfAvailable()).thenReturn(ownership);
        return ownership;
    }

    // ===== collect：归集入口的归属校验 =====

    /** 脚手架模式兼容：无 ConversationOwnership 实现时，归集流程照常往下走（走到证据提取才因无 provider 报错）。 */
    @Test
    void collect无ownership实现时照常走归集流程() {
        when(ownershipProvider.getIfAvailable()).thenReturn(null);
        when(evidenceProviders.getIfAvailable()).thenReturn(null);

        ClientException e = assertThrows(ClientException.class,
                () -> service.collect(new BadcaseCollectRequest(1L, "answer_irrelevant", null, null, null)));
        assertTrue(e.getMessage().contains("纯脚手架模式"),
                "应走到证据提取环节才报错，实际=" + e.getMessage());
    }

    @Test
    void collect普通用户点踩他人消息被拦截() {
        login("alice");
        ConversationOwnership ownership = ownershipThatThrows();

        assertThrows(ResourceNotFoundException.class,
                () -> service.collect(new BadcaseCollectRequest(1L, "answer_irrelevant", null, null, null)));
        verify(ownership).requireMessageReadable(1L);
    }

    @Test
    void collect可读消息时判权通过继续走归集流程() {
        login("alice");
        ConversationOwnership ownership = mock(ConversationOwnership.class);
        when(ownershipProvider.getIfAvailable()).thenReturn(ownership);
        when(evidenceProviders.getIfAvailable()).thenReturn(null);

        ClientException e = assertThrows(ClientException.class,
                () -> service.collect(new BadcaseCollectRequest(1L, "answer_irrelevant", null, null, null)));
        verify(ownership).requireMessageReadable(1L);
        assertTrue(e.getMessage().contains("纯脚手架模式"),
                "判权通过后应继续走到证据提取，实际=" + e.getMessage());
    }

    @Test
    void collect持eval_badcase_manage时跳过归属校验() {
        login("admin", "eval:badcase:manage");
        ConversationOwnership ownership = ownershipThatThrows();

        ClientException e = assertThrows(ClientException.class,
                () -> service.collect(new BadcaseCollectRequest(1L, "answer_irrelevant", null, null, null)));
        // 判权实现是"来就抛"的：没抛 = 压根没调用
        verify(ownership, never()).requireMessageReadable(any());
        assertTrue(e.getMessage().contains("纯脚手架模式"));
    }

    // ===== feedbackFlags：反馈标记查询的归属过滤 =====

    @Test
    void feedbackFlags无ownership实现时保持原行为() {
        when(ownershipProvider.getIfAvailable()).thenReturn(null);
        EvalItemEntity row = new EvalItemEntity();
        row.setId(7L);
        row.setOriginRef("{\"messageId\":5}");
        when(itemMapper.selectList(any())).thenReturn(List.of(row));

        Map<Long, Long> flags = service.feedbackFlags(List.of(5L, 6L));

        Map<Long, Long> expected = new HashMap<>();
        expected.put(5L, 7L);
        assertEquals(expected, flags);
    }

    @Test
    void feedbackFlags过滤后为空直接返回空Map不查库() {
        login("alice");
        ConversationOwnership ownership = mock(ConversationOwnership.class);
        when(ownershipProvider.getIfAvailable()).thenReturn(ownership);
        when(ownership.filterReadableMessageIds(any())).thenReturn(Set.of());

        assertEquals(Map.of(), service.feedbackFlags(List.of(1L, 2L)));
        verify(itemMapper, never()).selectList(any());
    }

    @Test
    void feedbackFlags只查过滤后的子集() {
        login("alice");
        ConversationOwnership ownership = mock(ConversationOwnership.class);
        when(ownershipProvider.getIfAvailable()).thenReturn(ownership);
        when(ownership.filterReadableMessageIds(List.of(1L, 2L, 3L))).thenReturn(Set.of(2L));
        EvalItemEntity row = new EvalItemEntity();
        row.setId(9L);
        row.setOriginRef("{\"messageId\":2}");
        when(itemMapper.selectList(any())).thenReturn(List.of(row));

        Map<Long, Long> flags = service.feedbackFlags(List.of(1L, 2L, 3L));

        Map<Long, Long> expected = new HashMap<>();
        expected.put(2L, 9L);
        assertEquals(expected, flags);
    }
}
