package com.jjx.customer.platform.auth.filter;

import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.JwtTokenService;
import com.jjx.customer.platform.auth.service.PermissionService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * JWT 认证过滤器（结构照参考项目 finance-auth 的 JwtAuthFilter，本项目多了免登模式）。
 *
 * <p>从 Authorization 头解析 Bearer 令牌，验签通过后<b>只取 token 里的 userId</b>，经
 * {@link PermissionService#getGrant} 按数据库当前值装配身份与权限（改权限 / 停用账号立即生效，
 * token 里的 roles 不作为授权依据）；用户不存在或已停用则不设身份，由授权规则返回 401/403。
 * {@code rag.auth.enabled=false}（本地免登）时没有有效身份就注入 local-admin——角色
 * [ADMIN, USER]、权限 = 全部启用的权限点。MCP key 过滤器已设的服务身份不覆盖。
 * 请求结束在 finally 里清掉 SecurityContext 与 {@link CurrentUserHolder}（容器线程复用，
 * 残留身份会串请求）。不标 @Component——由 SecurityConfig new 出来挂链，避免 Boot 再注册一遍。</p>
 */
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenService jwtTokenService;
    private final PermissionService permissionService;
    private final AuthProperties authProperties;

    public JwtAuthFilter(JwtTokenService jwtTokenService, PermissionService permissionService,
                         AuthProperties authProperties) {
        this.jwtTokenService = jwtTokenService;
        this.permissionService = permissionService;
        this.authProperties = authProperties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        try {
            // MCP key 过滤器（链上在本过滤器之前）已设服务身份时不覆盖
            if (!hasExistingAuthentication()) {
                ResolvedIdentity identity = resolvePrincipal(request);
                if (identity != null) {
                    applyIdentity(identity.principal(), identity.authorities());
                }
            }
            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
            CurrentUserHolder.clear();
        }
    }

    /**
     * 解析出的身份：principal + 完整 authorities（ROLE_<角色码> + 权限码）。
     * authorities 用 PermissionService.UserGrant 里现成的（角色判断 hasRole('ROLE_xxx') 也要走它）。
     */
    private record ResolvedIdentity(AuthPrincipal principal, List<SimpleGrantedAuthority> authorities) {
    }

    /** 按鉴权开关解析身份：null = 不设身份（匿名，交给授权规则 401/403） */
    private ResolvedIdentity resolvePrincipal(HttpServletRequest request) {
        String token = bearerToken(request);
        if (token != null) {
            AuthPrincipal fromToken = jwtTokenService.verify(token).orElse(null);
            if (fromToken != null) {
                // 只取 token 里的 userId（sub），身份与权限以数据库当前值为准
                Long userId;
                try {
                    userId = Long.valueOf(fromToken.userId());
                } catch (NumberFormatException e) {
                    userId = null;
                }
                PermissionService.UserGrant grant = permissionService.getGrant(userId);
                if (grant != null) {
                    return new ResolvedIdentity(grant.user(), grant.authorities());
                }
                // 用户不存在或已停用：不设身份（免登模式也不回落，避免停用账号在本地拿到管理员权限）
                return null;
            }
        }
        if (!authProperties.isEnabled()) {
            return localAdmin();
        }
        return null;
    }

    /** 免登模式下注入的本地管理员：角色 [ADMIN, USER]，权限 = 全部启用的权限点（现读不缓存） */
    private ResolvedIdentity localAdmin() {
        AuthPrincipal principal = new AuthPrincipal("local-admin", "admin", "本地管理员",
                Set.of("ADMIN", "USER"), Set.copyOf(permissionService.allEnabledPermissionCodes()));
        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        for (String role : principal.roles()) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
        }
        for (String code : principal.permissions()) {
            authorities.add(new SimpleGrantedAuthority(code));
        }
        return new ResolvedIdentity(principal, authorities);
    }

    private boolean hasExistingAuthentication() {
        Authentication existing = SecurityContextHolder.getContext().getAuthentication();
        if (existing == null || !existing.isAuthenticated()) {
            return false;
        }
        return !(existing instanceof AnonymousAuthenticationToken);
    }

    /** 同时写入 CurrentUserHolder（业务层取数口径）与 SecurityContext（授权判断口径，authorities 含 ROLE_ 与权限码） */
    private void applyIdentity(AuthPrincipal principal, List<SimpleGrantedAuthority> authorities) {
        CurrentUserHolder.set(principal);
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(principal, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    /** 解析 Bearer token；无 / 前缀不符 / 空值都返回 null */
    private String bearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || header.length() <= BEARER_PREFIX.length()
                || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        String token = header.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            return null;
        }
        return token;
    }
}
