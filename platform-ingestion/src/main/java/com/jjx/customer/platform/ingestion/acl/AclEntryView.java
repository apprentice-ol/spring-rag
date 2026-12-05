package com.jjx.customer.platform.ingestion.acl;

/**
 * 授权明细视图：主体类型 / id + 回显的展示名（角色名或用户 realName，查询时经
 * RbacSubjectDirectory 解析；解析不到时回显 id 本身）。
 */
public record AclEntryView(String subjectType, String subjectId, String subjectName) {
}
