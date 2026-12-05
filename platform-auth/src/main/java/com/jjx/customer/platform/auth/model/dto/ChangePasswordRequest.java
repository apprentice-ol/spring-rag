package com.jjx.customer.platform.auth.model.dto;

/**
 * 自己修改密码请求体（POST /auth/password）。
 *
 * @param oldPassword 旧密码（与库里的 BCrypt 哈希比对）
 * @param newPassword 新密码（6~72 个字符，UTF-8 不超过 72 字节）
 */
public record ChangePasswordRequest(String oldPassword, String newPassword) {
}
