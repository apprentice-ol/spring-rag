package com.jjx.customer.platform.auth.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import com.jjx.customer.platform.auth.filter.JwtAuthFilter;
import com.jjx.customer.platform.auth.filter.McpApiKeyAuthenticationFilter;
import com.jjx.customer.platform.auth.filter.McpToolCallAuthorizationFilter;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.JwtTokenService;
import com.jjx.customer.platform.auth.service.PermissionService;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Spring Security 配置（2026-12-03 RBAC 改造，结构照参考项目 finance-auth 的 SecurityConfig）。
 *
 * <p>无状态 JWT 鉴权：CSRF 关闭、会话不创建、不开 CORS；401「未登录或登录已过期」与
 * 403「没有权限执行该操作」统一输出 {@code {"code":..,"message":..}} JSON；方法级鉴权由
 * {@code @EnableMethodSecurity} 开启——<b>接口需要什么权限写在各控制器的 @PreAuthorize 注解上</b>，
 * 权限点目录（码值全集、默认授权）在 init.sql 的 sys_permission 种子里维护。
 * 路径规则只留非控制器资源：OPTIONS 放行；公开清单（登录 / 系统探测 / 健康检查 / API 文档 /
 * 静态资源）；{@code /mcp} 协议端点要求 observe:mcp:call；health 以外的 actuator 显式拒绝；
 * 其余 {@code authenticated()}。关掉 Spring Security 默认加的 Cache-Control 一组响应头
 * （前端带哈希的静态资源要保持可缓存）。两个认证过滤器在这里 new 出来挂链（<b>不注册成
 * bean</b>，否则 Boot 会把它们再注册一遍到 Servlet 容器，链内外各跑一次）：
 * 链上顺序 MCP key 过滤器 → {@link JwtAuthFilter} → MCP 工具级授权过滤器
 * （外部调 oo_* 诊断工具要有 observe:dashboard:view）→ UsernamePasswordAuthenticationFilter。</p>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /** 密码编码器（BCrypt）：登录比对与建号/改密入库都用它 */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   ObjectMapper objectMapper,
                                                   AuthProperties authProperties,
                                                   JwtTokenService jwtTokenService,
                                                   PermissionService permissionService,
                                                   @Value("${mcp.server.api-key:}") String mcpApiKey,
                                                   @Value("${mcp.server.api-key-observability-tools:false}")
                                                   boolean mcpApiKeyObservabilityTools) throws Exception {
        JwtAuthFilter jwtAuthFilter =
                new JwtAuthFilter(jwtTokenService, permissionService, authProperties);
        McpApiKeyAuthenticationFilter mcpKeyFilter =
                new McpApiKeyAuthenticationFilter(mcpApiKey, mcpApiKeyObservabilityTools);
        McpToolCallAuthorizationFilter mcpToolFilter = new McpToolCallAuthorizationFilter();

        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // 异步派发（/chat/stream 的 SseEmitter）与容器错误页派发放行：
                        // OncePerRequestFilter 默认不重跑，ASYNC 派发上没有身份，不豁免会被拦成 401/403
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        // 预检放行（保持原自研过滤器行为）
                        .requestMatchers(request -> "OPTIONS".equalsIgnoreCase(request.getMethod())).permitAll()
                        // 公开：登录 / 登出 / 系统探测 / 健康检查 / API 文档 / 前端静态资源 / 容器错误页
                        .requestMatchers("/error", "/auth/login", "/auth/logout", "/system/bootstrap",
                                "/ping/health", "/actuator/health",
                                "/", "/index.html", "/favicon.svg", "/favicon.ico", "/assets/**",
                                // Vben 5 构建产物：_app.config.js 在根目录，css/js/jse/img/svg 为产物子目录
                                "/_app.config.js", "/css/**", "/js/**", "/jse/**", "/img/**", "/svg/**", "/woff/**", "/woff2/**",
                                "/logo.png",
                                "/doc.html", "/v3/api-docs", "/v3/api-docs/**",
                                "/swagger-ui/**", "/webjars/**").permitAll()
                        // MCP 协议端点（非控制器）：凭据在过滤器层换算成 observe:mcp:call 服务身份，这里兜权限。
                        // 权限码与工具级授权过滤器共用一个定义：过滤器只对有这个权限的请求读请求体、判工具
                        .requestMatchers("/mcp").hasAuthority(McpToolCallAuthorizationFilter.MCP_CALL_AUTHORITY)
                        // health 以外的 actuator 端点不对外开放（已认证也拒绝）
                        .requestMatchers("/actuator/**").denyAll()
                        // 其余已登录即可；接口要什么权限由控制器上的 @PreAuthorize 决定
                        .anyRequest().authenticated())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, ex) ->
                                writeJson(response, objectMapper, 401, "未登录或登录已过期"))
                        .accessDeniedHandler((request, response, ex) ->
                                writeJson(response, objectMapper, 403, "没有权限执行该操作")))
                // 关闭默认的 Cache-Control: no-cache,no-store,max-age=0,must-revalidate 一组头：
                // 前端静态资源（assets/*.[hash].js 等）原本可缓存，不能被安全链路退化成每次回源
                .headers(headers -> headers.cacheControl(cacheControl -> cacheControl.disable()))
                // 链上顺序：mcpKeyFilter → jwtAuthFilter → mcpToolFilter（JWT 过滤器在 MCP key 过滤器之后；
                // 工具级授权要读已经算好的身份，所以放在 JWT 过滤器之后）
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(mcpKeyFilter, JwtAuthFilter.class)
                .addFilterAfter(mcpToolFilter, JwtAuthFilter.class);
        return http.build();
    }

    /** 输出本项目统一的错误 JSON 体（直接返回数据风格，无 ApiResponse 包装） */
    private void writeJson(jakarta.servlet.http.HttpServletResponse response, ObjectMapper objectMapper,
                           int code, String message) throws java.io.IOException {
        response.setStatus(code);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(Map.of("code", code, "message", message)));
    }
}
