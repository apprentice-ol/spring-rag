package com.jjx.customer.platform.ingestion.acl;

/**
 * 授权条目输入：主体类型（ROLE / USER）与主体 id（sys_role.id / sys_user.id 字符串）。
 */
public record AclEntryInput(String subjectType, String subjectId) {
}
