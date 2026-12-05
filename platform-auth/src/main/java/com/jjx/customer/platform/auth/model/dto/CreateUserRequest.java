package com.jjx.customer.platform.auth.model.dto;

import java.util.List;

/**
 * 创建用户请求体（POST /system/users）。
 *
 * @param username 登录名（^[a-zA-Z0-9_.-]{2,64}$ 且未占用）
 * @param password 初始密码（6~72 个字符，UTF-8 ≤72 字节；入库前 BCrypt）
 * @param realName 真实姓名（1~64 字符）
 * @param roleIds  初始角色 ID 列表（必须已存在且启用）
 */
public record CreateUserRequest(String username, String password, String realName, List<Long> roleIds) {
}
