package com.jjx.customer.platform.eval.badcase;

import com.jjx.customer.platform.eval.domain.BadcaseEvidence;

/**
 * bad case 线上对话证据提取 SPI：由对话业务模块提供实现，纯脚手架模式下允许不注册。
 */
public interface BadcaseEvidenceProvider {

    /**
     * 按 assistant 消息 id 提取原始现场证据快照；消息不存在返回 null。
     */
    BadcaseEvidence extract(Long messageId);
}
