package com.jjx.customer.platform.auth.model.dto;

/**
 * 创建角色请求体（POST /system/roles；权限点用 PUT /{id}/permissions 单独授权）。
 *
 * @param code 角色编码（^[A-Z][A-Z0-9_]{1,63}$ 且未占用）
 * @param name 角色名称（1~128 字符）
 */
public record CreateRoleRequest(String code, String name) {
}
