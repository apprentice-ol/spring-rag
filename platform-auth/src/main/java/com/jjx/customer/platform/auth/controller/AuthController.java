package com.jjx.customer.platform.auth.controller;

import com.jjx.customer.platform.auth.model.dto.ChangePasswordRequest;
import com.jjx.customer.platform.auth.model.dto.LoginRequest;
import com.jjx.customer.platform.auth.service.AuthService;
import com.jjx.customer.platform.auth.service.RbacUserService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口（结构照参考项目 finance-auth 的 AuthController，去掉刷新令牌 / SSO）：
 * 登录、登出、当前用户按钮权限码、自己改密码。登录 / 登出 / password / codes 公开或登录即可，
 * 不加权限注解。
 *
 * <p>登录响应对齐 Vben5 契约：{@code {accessToken, tokenType, expiresIn, user}}，
 * 本项目响应约定不变（直接返回数据，不加 ApiResponse 包装）；失败 401「用户名或密码错误」。
 * 账号存库（BCrypt），初始账号由 InitialAccountSeeder 用环境变量首次创建；token 只承载
 * 身份标识，角色与权限以数据库当前值为准。</p>
 */
@Slf4j
@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final RbacUserService userService;

    /** 账号密码登录（Vben5 标准契约） */
    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody LoginRequest request) {
        try {
            return ResponseEntity.ok(authService.login(request));
        } catch (BadCredentialsException e) {
            log.debug("[Auth] 登录失败: {}", e.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("code", 401, "message", "用户名或密码错误"));
        }
    }

    @PostMapping("/logout")
    public Map<String, Object> logout() {
        // 无状态 JWT：服务端不存会话，登出由前端丢弃 token 即可
        return Map.of("ok", true);
    }

    /** 当前用户的按钮权限码数组（登录即可；Vben5 前端用它做按钮级显隐） */
    @GetMapping("/codes")
    @PreAuthorize("isAuthenticated()")
    public List<String> codes() {
        return authService.codes(CurrentUserHolder.get());
    }

    /** 自己改密码：先验旧密码，新密码校验与管理员重置同一套（6~72 字符 / UTF-8 ≤72 字节） */
    @PostMapping("/password")
    public Map<String, Object> changeOwnPassword(@RequestBody ChangePasswordRequest request) {
        AuthPrincipal principal = CurrentUserHolder.get();
        if (principal == null) {
            return Map.of("code", 401, "message", "未登录或登录已过期");
        }
        userService.changeOwnPasswordByPrincipal(principal, request.oldPassword(), request.newPassword());
        return Map.of("ok", true);
    }
}
