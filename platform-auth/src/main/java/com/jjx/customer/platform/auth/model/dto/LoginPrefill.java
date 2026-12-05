package com.jjx.customer.platform.auth.model.dto;

/**
 * 登录页默认填写的账号（{@code /system/bootstrap} 的 {@code loginPrefill} 字段）。
 *
 * @param username 账号
 * @param password 密码明文——只有开启了 {@code rag.auth.login-prefill} 的内部 / 演示环境才会下发
 */
public record LoginPrefill(String username, String password) {
}
