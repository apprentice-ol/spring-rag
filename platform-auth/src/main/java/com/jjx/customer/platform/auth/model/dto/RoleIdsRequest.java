package com.jjx.customer.platform.auth.model.dto;

import java.util.List;

/**
 * 角色分配请求体（PUT /system/users/{id}/roles）。
 *
 * @param roleIds 角色 ID 全量列表（整体替换；必须已存在）
 */
public record RoleIdsRequest(List<Long> roleIds) {
}
