package com.jjx.customer.platform.conversation;

import java.util.Collection;
import java.util.Set;

/**
 * 会话归属（SPI）：按当前登录用户做会话级数据隔离的判权入口。
 *
 * <p>方向：eval（badcase 反馈）依赖本接口；delivery 模块提供实现（sa_conversation.owner_user_id）。
 * 依赖必须走 {@code ObjectProvider} 弱注入——纯脚手架模式（-DscaffoldOnly）下没有业务模块，
 * 本接口无实现 bean，eval 侧要能独立工作（无归属校验 = 全放行，与免登行为一致）。</p>
 *
 * <p>所有校验失败一律抛 {@code ResourceNotFoundException}（404）：对越权者不区分
 * "不存在"与"存在但不是你的"，不暴露他人数据的存在性。</p>
 */
public interface ConversationOwnership {

    /** 校验当前用户可读该消息所属会话，否则抛 ResourceNotFoundException（404，不暴露存在性）。 */
    void requireMessageReadable(Long messageId);

    /** 从候选消息 id 中过滤出当前用户有权读取的子集（不暴露他人消息）。 */
    Set<Long> filterReadableMessageIds(Collection<Long> messageIds);
}
