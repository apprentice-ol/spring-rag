package com.jjx.customer.platform.auth.model.dto;

/**
 * 用户视图里内嵌的角色引用。
 *
 * @param id   角色 ID
 * @param code 角色编码
 * @param name 角色名称
 */
public record RoleRef(Long id, String code, String name) {
}
