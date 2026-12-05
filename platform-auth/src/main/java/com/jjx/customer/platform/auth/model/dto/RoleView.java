package com.jjx.customer.platform.auth.model.dto;

import java.util.List;

/**
 * 角色管理接口的响应视图。
 *
 * @param id            角色 ID
 * @param code          角色编码
 * @param name          角色名称
 * @param builtin       是否内置（内置不可删，ADMIN 不允许改）
 * @param status        状态：1-启用，0-停用
 * @param permissionIds 拥有的权限点 ID 集合
 * @param userCount     角色下的用户数
 */
public record RoleView(Long id, String code, String name, Integer builtin, Integer status,
                       List<Long> permissionIds, long userCount) {
}
