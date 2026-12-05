package com.jjx.customer.platform.auth.model.dto;

/**
 * 更新角色请求体（PUT /system/roles/{id}；请求体里没有 code，内置角色的编码本就不可改）。
 *
 * @param name   角色名称（1~128 字符）
 * @param status 状态：1-启用，0-停用（内置 ADMIN 不允许修改）
 */
public record UpdateRoleRequest(String name, Integer status) {
}
