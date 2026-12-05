package com.jjx.customer.platform.delivery.message.entity;


import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("sa_conversation")
public class ConversationEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String conversationId;
    private String title;
    /** 会话归属用户（会话隔离：读写按 owner 过滤，越权按 404 处理不暴露存在性；免登兜底 local-admin） */
    private String ownerUserId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
