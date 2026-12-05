package com.jjx.customer.platform.auth.model.dto;

import java.util.List;

/**
 * 用户管理接口的响应视图（不直接暴露实体与密码哈希）。
 *
 * @param id          用户 ID
 * @param username    登录名
 * @param realName    真实姓名
 * @param email       邮箱
 * @param phone       手机号
 * @param status      状态：1-启用，0-停用
 * @param roles       挂着的角色（id + 编码 + 名称）
 * @param createdAt   创建时间（ISO-8601 字符串）
 * @param lastLoginAt 最近登录时间（ISO-8601 字符串，未登录过为空串）
 */
public record UserView(Long id, String username, String realName, String email, String phone,
                       Integer status, List<RoleRef> roles, String createdAt, String lastLoginAt) {
}
