package com.jjx.customer.platform.auth.model.dto;

/**
 * 更新用户请求体（PUT /system/users/{id}；角色与密码各有独立端点）。
 *
 * @param realName 真实姓名（1~64 字符）
 * @param status   状态：1-启用，0-停用（不能停用自己、不能停用最后一个可用管理员）
 */
public record UpdateUserRequest(String realName, Integer status) {
}
