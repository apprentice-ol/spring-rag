package com.jjx.customer.platform.delivery.message;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.jjx.customer.platform.business.trace.AgentTraceService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import com.jjx.customer.platform.delivery.message.entity.ConversationEntity;
import com.jjx.customer.platform.delivery.message.entity.MessageEntity;
import com.jjx.customer.platform.delivery.message.mapper.ConversationMapper;
import com.jjx.customer.platform.delivery.message.mapper.MessageMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话隔离判权单测：本人读写通过、他人 404、all 权限放行、/chat/stream 的客户端 UUID 规则、
 * 轨迹与诊断的归属判权、批量消息过滤（Mockito 全 mock，不碰数据库）。
 *
 * <p><b>为什么值得测</b>：判权逻辑错了不会报错，只会静默放行或静默 404——前者是越权事故，
 * 后者是"我的会话突然打不开"。这里把每条规则的通过/拒绝两侧都钉住。</p>
 */
class ConversationAccessServiceTest {

    private static final String ALICE = "alice";
    private static final String BOB = "bob";
    /** 别人的会话 id（alice 访问 bob 的会话场景） */
    private static final String CONV_ALICE = "conv-alice";
    private static final String CONV_BOB = "conv-bob";

    private ConversationMapper conversationMapper;
    private MessageMapper messageMapper;
    private AgentTraceService agentTraceService;
    private ConversationAccessService service;

    @BeforeEach
    void setUp() {
        // 脱离 MyBatis 运行时 LambdaQueryWrapper 的 select 需要实体的 TableInfo 缓存（幂等），
        // 同 platform-auth 的 RbacMapperTestSupport 口径
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ConversationEntity.class);
        TableInfoHelper.initTableInfo(assistant, MessageEntity.class);
        conversationMapper = mock(ConversationMapper.class);
        messageMapper = mock(MessageMapper.class);
        agentTraceService = mock(AgentTraceService.class);
        service = new ConversationAccessService(conversationMapper, messageMapper, agentTraceService);
    }

    @AfterEach
    void tearDown() {
        // 容器线程复用，不清会串到下一个用例（与生产 JwtAuthFilter 的 finally clear 口径一致）
        CurrentUserHolder.clear();
    }

    /** 登录为指定用户并授予权限码 */
    private void login(String userId, String... permissions) {
        CurrentUserHolder.set(new AuthPrincipal(userId, userId, userId, Set.of("USER"), Set.of(permissions)));
    }

    private static ConversationEntity conversation(String conversationId, String ownerUserId) {
        ConversationEntity entity = new ConversationEntity();
        entity.setConversationId(conversationId);
        entity.setOwnerUserId(ownerUserId);
        return entity;
    }

    private static MessageEntity message(long id, String conversationId) {
        MessageEntity entity = new MessageEntity();
        entity.setId(id);
        entity.setConversationId(conversationId);
        return entity;
    }

    // ===== requireReadable / requireWritable：本人通过，他人 404 =====

    @Test
    void 本人读自己的会话通过() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_ALICE, ALICE));

        ConversationEntity entity = service.requireReadable(CONV_ALICE);

        assertEquals(CONV_ALICE, entity.getConversationId());
    }

    @Test
    void 本人写自己的会话通过() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_ALICE, ALICE));

        ConversationEntity entity = service.requireWritable(CONV_ALICE);

        assertEquals(CONV_ALICE, entity.getConversationId());
    }

    @Test
    void 他人读会话返回404不暴露存在性() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));

        ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
                () -> service.requireReadable(CONV_BOB));
        assertTrue(e.getMessage().contains("会话不存在"), "404 文案不能区分『不存在』与『不是你的』");
    }

    @Test
    void 他人写会话返回404() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));

        assertThrows(ResourceNotFoundException.class, () -> service.requireWritable(CONV_BOB));
    }

    @Test
    void 会话不存在时读写都返回404() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(null);

        assertThrows(ResourceNotFoundException.class, () -> service.requireReadable("ghost"));
        assertThrows(ResourceNotFoundException.class, () -> service.requireWritable("ghost"));
    }

    @Test
    void 未登录读会话一律拒绝() {
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_ALICE, ALICE));

        assertThrows(ResourceNotFoundException.class, () -> service.requireReadable(CONV_ALICE));
    }

    // ===== list-all / manage-all：跨所有者放行 =====

    @Test
    void 持list_all可读他人会话() {
        login(ALICE, "chat:conversation:list-all");
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));

        assertSame(CONV_BOB, service.requireReadable(CONV_BOB).getConversationId());
    }

    @Test
    void 持manage_all可写他人会话() {
        login(ALICE, "chat:conversation:manage-all");
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));

        assertSame(CONV_BOB, service.requireWritable(CONV_BOB).getConversationId());
    }

    /** 读权限不能替代写权限：只有 list-all 的人删他人会话仍要 404。 */
    @Test
    void 只有list_all不能写他人会话() {
        login(ALICE, "chat:conversation:list-all");
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));

        assertThrows(ResourceNotFoundException.class, () -> service.requireWritable(CONV_BOB));
    }

    // ===== currentUserId / currentUserIdOrDefault =====

    @Test
    void 免登时写路径兜底local_admin() {
        assertEquals("local-admin", service.currentUserIdOrDefault());
        assertNull(service.currentUserId());

        login(ALICE);
        assertEquals(ALICE, service.currentUserIdOrDefault());
    }

    // ===== requireStreamWritable：/chat/stream 的客户端 UUID 规则 =====

    @Test
    void stream空白会话id直接放行不查库() {
        login(ALICE);

        service.requireStreamWritable(null);
        service.requireStreamWritable("  ");

        verify(conversationMapper, never()).selectOne(any());
    }

    @Test
    void stream新客户端UUID查无此行放行() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(null);

        service.requireStreamWritable("client-uuid-new");
    }

    @Test
    void stream已有他人会话返回404() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));

        assertThrows(ResourceNotFoundException.class, () -> service.requireStreamWritable(CONV_BOB));
    }

    @Test
    void stream本人会话与manage_all放行() {
        login(ALICE);
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_ALICE, ALICE));
        service.requireStreamWritable(CONV_ALICE);

        login(ALICE, "chat:conversation:manage-all");
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));
        service.requireStreamWritable(CONV_BOB);
    }

    // ===== requireMessageReadable：SPI 入口 =====

    @Test
    void 消息不存在返回404() {
        login(ALICE);
        when(messageMapper.selectById(9L)).thenReturn(null);

        ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
                () -> service.requireMessageReadable(9L));
        assertTrue(e.getMessage().contains("消息不存在"));
    }

    @Test
    void 本人消息通过他人消息404() {
        login(ALICE);
        when(messageMapper.selectById(1L)).thenReturn(message(1L, CONV_ALICE));
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_ALICE, ALICE));
        service.requireMessageReadable(1L);

        when(messageMapper.selectById(2L)).thenReturn(message(2L, CONV_BOB));
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));
        assertThrows(ResourceNotFoundException.class, () -> service.requireMessageReadable(2L));
    }

    // ===== requireTraceMessageReadable：/agent/traces/by-message =====

    @Test
    void 轨迹管理员放行任意消息不查归属() {
        login(ALICE, "agent:trace:list");

        service.requireTraceMessageReadable(999L);

        verify(messageMapper, never()).selectById(any());
    }

    @Test
    void 轨迹按消息归属判权本人通过他人404() {
        login(ALICE);
        // 消息不存在 → 404（先于会话判权）
        when(messageMapper.selectById(7L)).thenReturn(null);
        assertThrows(ResourceNotFoundException.class, () -> service.requireTraceMessageReadable(7L));
        // 本人消息 → 通过
        when(messageMapper.selectById(1L)).thenReturn(message(1L, CONV_ALICE));
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_ALICE, ALICE));
        service.requireTraceMessageReadable(1L);
        // 他人消息 → 404
        when(messageMapper.selectById(2L)).thenReturn(message(2L, CONV_BOB));
        when(conversationMapper.selectOne(any())).thenReturn(conversation(CONV_BOB, BOB));
        assertThrows(ResourceNotFoundException.class, () -> service.requireTraceMessageReadable(2L));
    }

    /** list-all 也能看轨迹（会话全可见的人看自己可见的消息轨迹合乎直觉）。 */
    @Test
    void 轨迹list_all放行() {
        login(ALICE, "chat:conversation:list-all");

        service.requireTraceMessageReadable(42L);

        verify(messageMapper, never()).selectById(any());
    }

    // ===== requireTraceIdReadable：/diagnose/trace =====

    @Test
    void 诊断管理员放行任意traceId不查库() {
        login(ALICE, "agent:trace:list");

        service.requireTraceIdReadable("otel-trace-1");

        verify(agentTraceService, never()).findConversationIdsByTraceId(any());
        verify(conversationMapper, never()).selectCount(any());
    }

    @Test
    void 诊断list_all放行() {
        login(ALICE, "chat:conversation:list-all");

        service.requireTraceIdReadable("otel-trace-2");

        verify(agentTraceService, never()).findConversationIdsByTraceId(any());
    }

    @Test
    void 诊断traceId无轨迹返回404() {
        login(ALICE);
        when(agentTraceService.findConversationIdsByTraceId("otel-none")).thenReturn(List.of());

        ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
                () -> service.requireTraceIdReadable("otel-none"));
        assertTrue(e.getMessage().contains("链路不存在或无权诊断"));
    }

    @Test
    void 诊断traceId会话全部不属于返回404() {
        login(ALICE);
        when(agentTraceService.findConversationIdsByTraceId("otel-bob"))
                .thenReturn(List.of(CONV_BOB, "conv-bob-2"));
        // 批量判权：in(会话) + eq(owner=alice) 查不到任何行
        when(conversationMapper.selectCount(any())).thenReturn(0L);

        assertThrows(ResourceNotFoundException.class, () -> service.requireTraceIdReadable("otel-bob"));
    }

    @Test
    void 诊断traceId其一会话属于本人通过() {
        login(ALICE);
        when(agentTraceService.findConversationIdsByTraceId("otel-mixed"))
                .thenReturn(List.of(CONV_BOB, CONV_ALICE));
        when(conversationMapper.selectCount(any())).thenReturn(1L);

        service.requireTraceIdReadable("otel-mixed");
    }

    // ===== filterReadableMessageIds：批量过滤 =====

    @Test
    void 批量过滤空输入返回空集() {
        login(ALICE);
        assertEquals(Set.of(), service.filterReadableMessageIds(List.of()));
        // List.of 不接受 null 元素，含 null 的候选列表用 Arrays.asList 构造
        assertEquals(Set.of(), service.filterReadableMessageIds(Arrays.asList(null, null)));
    }

    @Test
    void 批量过滤未登录返回空集() {
        assertEquals(Set.of(), service.filterReadableMessageIds(List.of(1L, 2L)));
        verify(messageMapper, never()).selectList(any());
    }

    @Test
    void 批量过滤管理员全放行并丢弃null() {
        login(ALICE, "chat:conversation:list-all");

        assertEquals(Set.of(1L, 3L), service.filterReadableMessageIds(Arrays.asList(1L, null, 3L)));

        login(ALICE, "eval:badcase:list");
        assertEquals(Set.of(1L, 3L), service.filterReadableMessageIds(Arrays.asList(1L, null, 3L)));

        login(ALICE, "eval:badcase:manage");
        assertEquals(Set.of(1L, 3L), service.filterReadableMessageIds(Arrays.asList(1L, null, 3L)));

        verify(messageMapper, never()).selectList(any());
    }

    @Test
    void 批量过滤普通用户只留自己会话的消息() {
        login(ALICE);
        // 消息 1/3 属于 alice 的会话，消息 2 属于 bob 的会话
        when(messageMapper.selectList(any())).thenReturn(List.of(
                message(1L, CONV_ALICE), message(2L, CONV_BOB), message(3L, CONV_ALICE)));
        when(conversationMapper.selectList(any())).thenReturn(List.of(conversation(CONV_ALICE, ALICE)));

        Set<Long> readable = service.filterReadableMessageIds(List.of(1L, 2L, 3L));

        assertEquals(Set.of(1L, 3L), readable);
    }

    @Test
    void 批量过滤会话全不属于返回空集() {
        login(ALICE);
        when(messageMapper.selectList(any())).thenReturn(List.of(message(2L, CONV_BOB)));
        when(conversationMapper.selectList(any())).thenReturn(List.of());

        assertEquals(Set.of(), service.filterReadableMessageIds(List.of(2L)));
    }
}
