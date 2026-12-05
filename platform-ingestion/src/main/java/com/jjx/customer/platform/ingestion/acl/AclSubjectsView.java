package com.jjx.customer.platform.ingestion.acl;

import java.util.List;

/**
 * 可选授权主体（GET /docs/acl-subjects 响应）：前端可见范围编辑器的下拉数据源。
 *
 * @param roles 启用角色列表
 * @param users 启用用户列表（同时带 username / realName / displayName，新旧前端都可直接用）
 */
public record AclSubjectsView(List<RoleItem> roles, List<UserItem> users) {

    /** 角色项 */
    public record RoleItem(String id, String code, String name) {
    }

    /** 用户项：displayName 是 realName 为空时兜底 username 的合并字段 */
    public record UserItem(String id, String username, String realName, String displayName) {
    }
}
