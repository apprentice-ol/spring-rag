package com.jjx.customer.platform.auth.model.dto;

/**
 * 登录请求体（POST /auth/login）。
 *
 * @param username 登录用户名
 * @param password 明文密码（HTTPS 下传输，服务端只留 BCrypt 哈希）
 */
public record LoginRequest(String username, String password) {
}
