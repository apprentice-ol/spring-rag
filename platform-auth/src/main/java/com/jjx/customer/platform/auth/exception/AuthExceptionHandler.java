package com.jjx.customer.platform.auth.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 方法级安全（@PreAuthorize）拒绝与登录态异常的统一出口（最高优先级 @RestControllerAdvice，
 * 结构照参考项目 finance-auth 的 GlobalExceptionHandler）。
 *
 * <p>已登录但权限不足时，注解拦截在 MVC 层抛 {@link AccessDeniedException}，若不接住会被
 * bootstrap 的全局兜底异常处理器转成 500——这里转成 403「没有权限执行该操作」；
 * {@link AuthenticationException} 转 401「未登录或登录已过期」（登录接口的「用户名或密码错误」
 * 由 AuthController 自己 catch，不走这里）。过滤器层的 401 / 403 由 SecurityConfig 里的
 * 入口点与拒绝处理器输出，不经过本类。</p>
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class AuthExceptionHandler {

    @ExceptionHandler(AccessDeniedException.class)
    public void handleAccessDenied(HttpServletRequest request, HttpServletResponse response,
                                   AccessDeniedException e) throws IOException {
        write(response, 403, "没有权限执行该操作");
    }

    @ExceptionHandler(AuthenticationException.class)
    public void handleAuthentication(HttpServletRequest request, HttpServletResponse response,
                                     AuthenticationException e) throws IOException {
        write(response, 401, "未登录或登录已过期");
    }

    /** 状态码只标记响应，异常不继续抛（避免再被低优先级 advice / 容器 error 页接管） */
    private void write(HttpServletResponse response, int code, String message) throws IOException {
        response.setStatus(code);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":" + code + ",\"message\":\"" + message + "\"}");
    }
}
