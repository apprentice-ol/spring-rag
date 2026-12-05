package com.jjx.customer.platform.auth.model.dto;

/**
 * 管理员重置用户密码请求体（PUT /system/users/{id}/password）。
 *
 * @param password 新明文密码（6~72 个字符，UTF-8 ≤72 字节；入库前 BCrypt）
 */
public record ResetPasswordRequest(String password) {
}
