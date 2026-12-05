package com.jjx.customer.platform.auth.filter;

import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * MCP 端点（{@code /mcp}）可选 API Key 认证过滤器（Spring Security 链内运行，在 token 过滤器
 * 之前——服务身份先写进 SecurityContext，token 过滤器看到已有身份就不覆盖）。
 *
 * <p>未配置 {@code mcp.server.api-key}（为空或空白）时直接放行，保持本地开发零阻碍。配置后：
 * {@code X-API-Key} 有值但不等（常量时间比较）→ 直接 401 不再往下走；X-API-Key 或
 * {@code Authorization: Bearer} 等于配置的 key → 认证为服务身份（只有 observe:mcp:call 权限）；
 * 只带 Bearer 且不等于 key（可能是平台 JWT）→ 放行交给 token 过滤器；什么凭据都没带 → 401。
 * {@code /mcp/admin/**} 是管理台接口，走 JWT 的 mcp:admin 权限，本过滤器不处理。</p>
 *
 * <p>服务身份默认只有 {@code observe:mcp:call}：能调 knowledge_* 工具（只见公开文档），
 * 调不了 oo_* 诊断工具（{@link McpToolCallAuthorizationFilter} 另有权限要求）。
 * 确实要让持 Key 的外部诊断 Agent 查日志与链路时，显式打开
 * {@code mcp.server.api-key-observability-tools}，服务身份才会多出 {@code observe:dashboard:view}。</p>
 */
public class McpApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String UNAUTHORIZED_BODY =
            "{\"code\":401,\"message\":\"MCP 未授权访问：请提供有效的 Authorization Bearer 或 X-API-Key\"}";

    /** 服务身份：无角色，只有 observe:mcp:call（调用协议端点够用，进不了管理台） */
    private static final AuthPrincipal MCP_SERVICE = new AuthPrincipal(
            "mcp-api-key", "mcp-service", "MCP 服务", Set.of(), Set.of("observe:mcp:call"));

    /** 打开 api-key-observability-tools 后的服务身份：多了 observe:dashboard:view，能通过 /mcp 调 oo_* 诊断工具 */
    private static final AuthPrincipal MCP_SERVICE_WITH_OBSERVABILITY = new AuthPrincipal(
            "mcp-api-key", "mcp-service", "MCP 服务", Set.of(),
            Set.of("observe:mcp:call", McpToolCallAuthorizationFilter.OBSERVABILITY_TOOL_AUTHORITY));

    private final byte[] expectedKeyBytes;
    private final boolean observabilityToolsAllowed;

    public McpApiKeyAuthenticationFilter(String apiKey) {
        this(apiKey, false);
    }

    public McpApiKeyAuthenticationFilter(String apiKey, boolean observabilityToolsAllowed) {
        if (apiKey == null || apiKey.isBlank()) {
            this.expectedKeyBytes = null;
        } else {
            this.expectedKeyBytes = apiKey.trim().getBytes(StandardCharsets.UTF_8);
        }
        this.observabilityToolsAllowed = observabilityToolsAllowed;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        try {
            if (expectedKeyBytes == null) {
                filterChain.doFilter(request, response);
                return;
            }
            String path = McpRequestPaths.appPath(request);
            if (!isMcpProtocolPath(path)) {
                filterChain.doFilter(request, response);
                return;
            }

            String apiKeyHeader = trimToNull(request.getHeader("X-API-Key"));
            if (apiKeyHeader != null) {
                if (MessageDigest.isEqual(expectedKeyBytes, apiKeyHeader.getBytes(StandardCharsets.UTF_8))) {
                    applyServiceIdentity();
                    filterChain.doFilter(request, response);
                } else {
                    writeUnauthorized(response);
                }
                return;
            }
            String bearer = bearerToken(request);
            if (bearer != null) {
                if (MessageDigest.isEqual(expectedKeyBytes, bearer.getBytes(StandardCharsets.UTF_8))) {
                    applyServiceIdentity();
                }
                // 不等于 key 也放行：可能是平台 JWT，交给 token 过滤器按用户身份处理
                filterChain.doFilter(request, response);
                return;
            }
            writeUnauthorized(response);
        } finally {
            SecurityContextHolder.clearContext();
            CurrentUserHolder.clear();
        }
    }

    /** 只处理 MCP 协议端点：/mcp 精确路径与 /mcp/ 子路径，/mcp/admin/**（管理台）除外 */
    private boolean isMcpProtocolPath(String path) {
        if ("/mcp".equals(path)) {
            return true;
        }
        if (!path.startsWith("/mcp/")) {
            return false;
        }
        return !path.startsWith("/mcp/admin");
    }

    /** 服务身份同样要进 CurrentUserHolder（MCP 工具调用链路按 holder 取用户）；权限集与 SecurityContext 里的授权保持一致 */
    private void applyServiceIdentity() {
        AuthPrincipal principal = MCP_SERVICE;
        if (observabilityToolsAllowed) {
            principal = MCP_SERVICE_WITH_OBSERVABILITY;
        }
        CurrentUserHolder.set(principal);
        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        for (String permission : principal.permissions()) {
            authorities.add(new SimpleGrantedAuthority(permission));
        }
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(principal, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(UNAUTHORIZED_BODY);
    }

    /** 解析 Bearer token；无 / 前缀不符 / 空值都返回 null */
    private String bearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || header.length() <= BEARER_PREFIX.length()
                || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        return trimToNull(header.substring(BEARER_PREFIX.length()));
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed;
    }
}
