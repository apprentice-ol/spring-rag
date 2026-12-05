package com.jjx.customer.platform.ingestion.acl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 文档可见范围授权行，映射 sa_doc_acl 表。
 *
 * <p>一条授权 = 「某个目标（文件集 / 独立文档）对某个主体（角色 / 用户）显式放行」。
 * 只有 PRIVATE 目标需要授权行；PUBLIC 目标人人可见，清掉对应行即可。</p>
 */
@Data
@TableName("sa_doc_acl")
public class DocAclEntity {

    /** 自增主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 目标类型：COLLECTION（文件集）/ DOCUMENT（独立文档） */
    private String targetType;

    /** 目标标识：集合 id 或 docId（均按字符串存） */
    private String targetId;

    /** 主体类型：ROLE（角色）/ USER（用户） */
    private String subjectType;

    /** 主体标识：sys_role.id / sys_user.id 字符串 */
    private String subjectId;

    /** 授权时间 */
    private LocalDateTime createdAt;
}
