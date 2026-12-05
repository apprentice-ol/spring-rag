package com.jjx.customer.platform.auth.model.dto;

import java.util.List;

/**
 * 角色授权请求体（PUT /system/roles/{id}/permissions）。
 *
 * @param permissionIds 权限点 ID 全量列表（整体替换；必须真实存在）
 */
public record PermissionIdsRequest(List<Long> permissionIds) {
}
