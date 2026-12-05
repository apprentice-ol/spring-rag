package com.jjx.customer.platform.delivery.message;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.jjx.customer.platform.business.trace.AgentTraceService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import com.jjx.customer.platform.common.exception.ResourceNotFoundException;
import com.jjx.customer.platform.conversation.ConversationOwnership;
import com.jjx.customer.platform.delivery.message.entity.ConversationEntity;
import com.jjx.customer.platform.delivery.message.entity.MessageEntity;
import com.jjx.customer.platform.delivery.message.mapper.ConversationMapper;
import com.jjx.customer.platform.delivery.message.mapper.MessageMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 会话归属判权（{@link ConversationOwnership} 的业务实现）：会话隔离的统一入口。
 *
 * <p>规则：会话属于当前登录用户（sa_conversation.owner_user_id = principal.userId）才可读写；
 * 越权一律抛 {@link ResourceNotFoundException}（404）——对越权者不区分「不存在」与「存在但不是你的」，
 * 不暴露他人数据的存在性。持有 {@code chat:conversation:list-all} / {@code chat:conversation:manage-all}
 * 的用户跨所有者读/写；持有 {@code agent:trace:list} 的用户可查任意轨迹与诊断任意 traceId。</p>
 *
 * <p>免登/单测等无登录身份的场景：读一律拒绝（没有身份就没有归属），写路径由
 * {@link #currentUserIdOrDefault()} 兜底 {@code local-admin}（与 ChatMessageWriter 建行口径一致）。</p>
 */
@Service
@RequiredArgsConstructor
public class ConversationAccessService implements ConversationOwnership {

    /** 免登模式的归属兜底用户（init.sql 迁移语句把存量会话也归到它名下） */
    private static final String FALLBACK_USER = "local-admin";

    private final ConversationMapper conversationMapper;
    private final MessageMapper messageMapper;
    private final AgentTraceService agentTraceService;

    /** 是否可读所有人的会话（chat:conversation:list-all） */
    public boolean canReadAll() {
        AuthPrincipal principal = CurrentUserHolder.get();
        return principal != null && principal.hasPermission("chat:conversation:list-all");
    }

    /** 是否可操作所有人的会话（chat:conversation:manage-all） */
    public boolean canManageAll() {
        AuthPrincipal principal = CurrentUserHolder.get();
        return principal != null && principal.hasPermission("chat:conversation:manage-all");
    }

    /** 是否可查所有人的轨迹与诊断任意链路（agent:trace:list） */
    public boolean canReadAllTraces() {
        AuthPrincipal principal = CurrentUserHolder.get();
        return principal != null && principal.hasPermission("agent:trace:list");
    }

    /** 当前登录用户的 id；未登录返回 null */
    public String currentUserId() {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (principal == null) {
            return null;
        }
        return principal.userId();
    }

    /** 当前登录用户的 id；未登录兜底 local-admin（写路径建行用，兼容单测/内部调用） */
    public String currentUserIdOrDefault() {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (principal == null) {
            return FALLBACK_USER;
        }
        return principal.userId();
    }

    /** 读会话（查历史消息）：不存在或不是你的 → 404 */
    public ConversationEntity requireReadable(String conversationId) {
        ConversationEntity entity = conversationMapper.selectOne(Wrappers.lambdaQuery(ConversationEntity.class)
                .eq(ConversationEntity::getConversationId, conversationId));
        if (entity == null) {
            throw new ResourceNotFoundException("会话不存在: " + conversationId);
        }
        if (!canReadAll() && !Objects.equals(entity.getOwnerUserId(), currentUserId())) {
            throw new ResourceNotFoundException("会话不存在: " + conversationId);
        }
        return entity;
    }

    /** 写会话（删除/取消流）：同上，判 manage-all */
    public ConversationEntity requireWritable(String conversationId) {
        ConversationEntity entity = conversationMapper.selectOne(Wrappers.lambdaQuery(ConversationEntity.class)
                .eq(ConversationEntity::getConversationId, conversationId));
        if (entity == null) {
            throw new ResourceNotFoundException("会话不存在: " + conversationId);
        }
        if (!canManageAll() && !Objects.equals(entity.getOwnerUserId(), currentUserId())) {
            throw new ResourceNotFoundException("会话不存在: " + conversationId);
        }
        return entity;
    }

    /**
     * 发消息专用的写判权（/chat/stream：前端可能带新建的客户端 UUID）。
     * <p>conversationId 为空/空白直接放行（后续 ensureConversation 以当前用户建行）；
     * 查库不存在也直接放行（同一理由）；已存在则必须是你的（或 manage-all），否则 404。</p>
     */
    public void requireStreamWritable(String conversationId) {
        if (!StringUtils.hasText(conversationId)) {
            return;
        }
        ConversationEntity entity = conversationMapper.selectOne(Wrappers.lambdaQuery(ConversationEntity.class)
                .eq(ConversationEntity::getConversationId, conversationId));
        if (entity == null) {
            return;
        }
        if (!canManageAll() && !Objects.equals(entity.getOwnerUserId(), currentUserId())) {
            throw new ResourceNotFoundException("会话不存在: " + conversationId);
        }
    }

    /** {@link ConversationOwnership}：消息可读 = 所属会话可读 */
    @Override
    public void requireMessageReadable(Long messageId) {
        MessageEntity message = messageMapper.selectById(messageId);
        if (message == null) {
            throw new ResourceNotFoundException("消息不存在: " + messageId);
        }
        requireReadable(message.getConversationId());
    }

    /**
     * 轨迹按消息查询（/agent/traces/by-message，对话页气泡「查看轨迹」）的判权。
     * <p>有 {@code agent:trace:list}（或 list-all）放行；否则消息必须存在且所属会话是你的。</p>
     */
    public void requireTraceMessageReadable(Long messageId) {
        if (canReadAllTraces() || canReadAll()) {
            return;
        }
        MessageEntity message = messageMapper.selectById(messageId);
        if (message == null) {
            throw new ResourceNotFoundException("消息不存在: " + messageId);
        }
        requireReadable(message.getConversationId());
    }

    /**
     * 按 traceId 诊断（/diagnose/trace）的判权。
     * <p>有 {@code agent:trace:list}（或 list-all）放行（管理员可诊断任意 OpenObserve traceId）；
     * 否则该 traceId 必须落过轨迹、且其中至少一个会话是你的——批量一次查 sa_conversation
     * （in + eq owner），不逐个会话查库。都不满足 → 404（同样不暴露链路是否存在）。</p>
     */
    public void requireTraceIdReadable(String traceId) {
        if (canReadAllTraces() || canReadAll()) {
            return;
        }
        String userId = currentUserId();
        List<String> conversationIds = agentTraceService.findConversationIdsByTraceId(traceId);
        if (conversationIds.isEmpty()) {
            throw new ResourceNotFoundException("链路不存在或无权诊断: " + traceId);
        }
        if (userId == null) {
            throw new ResourceNotFoundException("链路不存在或无权诊断: " + traceId);
        }
        Long ownedCount = conversationMapper.selectCount(Wrappers.lambdaQuery(ConversationEntity.class)
                .in(ConversationEntity::getConversationId, conversationIds)
                .eq(ConversationEntity::getOwnerUserId, userId));
        if (ownedCount == null || ownedCount == 0) {
            throw new ResourceNotFoundException("链路不存在或无权诊断: " + traceId);
        }
    }

    /**
     * {@link ConversationOwnership}：批量过滤出当前用户可读的消息 id（badcase 反馈标记用）。
     * <p>管理员 / eval:badcase 侧全量权限放行（他们本来就能管理所有反馈）；两段批量查询
     * （消息 → 会话归属）拿到可读子集，全程无 N+1。</p>
     */
    @Override
    public Set<Long> filterReadableMessageIds(Collection<Long> messageIds) {
        Set<Long> candidates = new HashSet<>();
        for (Long id : messageIds) {
            if (id != null) {
                candidates.add(id);
            }
        }
        if (candidates.isEmpty()) {
            return Set.of();
        }
        AuthPrincipal principal = CurrentUserHolder.get();
        if (canReadAll()
                || (principal != null && (principal.hasPermission("eval:badcase:list")
                        || principal.hasPermission("eval:badcase:manage")))) {
            return candidates;
        }
        String userId = currentUserId();
        if (userId == null) {
            return Set.of();
        }
        // 第一段：消息 → 所属会话（只取 id + conversationId）
        List<MessageEntity> messages = messageMapper.selectList(Wrappers.lambdaQuery(MessageEntity.class)
                .select(MessageEntity::getId, MessageEntity::getConversationId)
                .in(MessageEntity::getId, candidates));
        Set<String> conversationIds = new HashSet<>();
        for (MessageEntity message : messages) {
            if (StringUtils.hasText(message.getConversationId())) {
                conversationIds.add(message.getConversationId());
            }
        }
        if (conversationIds.isEmpty()) {
            return Set.of();
        }
        // 第二段：会话 → 当前用户名下的那些（只取 conversationId）
        List<ConversationEntity> owned = conversationMapper.selectList(Wrappers.lambdaQuery(ConversationEntity.class)
                .select(ConversationEntity::getConversationId)
                .in(ConversationEntity::getConversationId, conversationIds)
                .eq(ConversationEntity::getOwnerUserId, userId));
        Set<String> ownedConversationIds = new HashSet<>();
        for (ConversationEntity conversation : owned) {
            ownedConversationIds.add(conversation.getConversationId());
        }
        Set<Long> readable = new HashSet<>();
        for (MessageEntity message : messages) {
            if (ownedConversationIds.contains(message.getConversationId())) {
                readable.add(message.getId());
            }
        }
        return readable;
    }
}
