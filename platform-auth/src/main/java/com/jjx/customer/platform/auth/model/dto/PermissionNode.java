package com.jjx.customer.platform.auth.model.dto;

import java.util.List;

/**
 * 权限点树节点（GET /system/permissions），角色授权界面渲染树形多选框用。
 *
 * @param id       权限点 ID
 * @param parentId 父节点 ID（根为 0）
 * @param type     类型：DIR / MENU / BUTTON
 * @param code     权限编码（与 @PreAuthorize 里的字符串一致）
 * @param name     显示名称
 * @param sort     排序号
 * @param status   状态：1-启用，0-停用
 * @param children 子节点
 */
public record PermissionNode(Long id, Long parentId, String type, String code, String name,
                             Integer sort, Integer status, List<PermissionNode> children) {
}
