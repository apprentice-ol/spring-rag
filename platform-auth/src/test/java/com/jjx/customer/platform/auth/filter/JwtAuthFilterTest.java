package com.jjx.customer.platform.auth.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.JwtTokenService;
import com.jjx.customer.platform.auth.service.PermissionService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * JwtAuthFilter 单测（取代原 TokenAuthenticationFilterTest）：免登注入 local-admin（权限 =
 * sys_permission 全部启用权限点）、免登带有效 token 用数据库身份、鉴权开启时身份与权限来自
 * PermissionService.getGrant（token 里的 roles 不作授权依据）、用户停用 / token 无效无身份、
 * MCP 服务身份不被覆盖、匿名 Authentication 不视为已有身份、请求结束两个上下文都清理。
 */
class JwtAuthFilterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TEST_SECRET = "jwt-filter-test-secret";
    /** sys_permission 里全部启用的权限点（mock） */
    private static final List<String> ALL_ENABLED_CODES =
            List.of("chat:chat:send", "chat:conversation:list", "observe:mcp:call", "system:user:list");

    /** 记录链上看到的身份；请求结束后 holder / SecurityContext 必然已被 finally 清空 */
    private static final class CapturingChain implements FilterChain {
        boolean invoked;
        AuthPrincipal principalAtRequest;
        Authentication authenticationAtRequest;

        @Override
        public void doFilter(ServletRequest request, ServletResponse response) {
            invoked = true;
            principalAtRequest = CurrentUserHolder.get();
            authenticationAtRequest = SecurityContextHolder.getContext().getAuthentication();
        }
    }

    private PermissionService permissionService;
    private CapturingChain chain;

    @BeforeEach
    void setUp() {
        permissionService = mock(PermissionService.class);
        when(permissionService.allEnabledPermissionCodes()).thenReturn(ALL_ENABLED_CODES);
        chain = new CapturingChain();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        CurrentUserHolder.clear();
    }

    private JwtTokenService jwtService(boolean enabled) {
        AuthProperties props = new AuthProperties();
        props.setEnabled(enabled);
        props.setJwtSecret(TEST_SECRET);
        return new JwtTokenService(props, MAPPER);
    }

    private JwtAuthFilter newFilter(boolean enabled, JwtTokenService jwt) {
        AuthProperties props = new AuthProperties();
        props.setEnabled(enabled);
        props.setJwtSecret(TEST_SECRET);
        return new JwtAuthFilter(jwt, permissionService, props);
    }

    private MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/rag" + path);
        request.setContextPath("/api/rag");
        request.setServletPath(path);
        return request;
    }

    private MockHttpServletResponse runFilter(JwtAuthFilter filter, MockHttpServletRequest req)
            throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(req, response, chain);
        return response;
    }

    @Test
    void 免登模式无token注入localAdmin且带全部启用权限点() throws Exception {
        JwtAuthFilter filter = newFilter(false, jwtService(false));

        runFilter(filter, request("GET", "/chat"));

        assertTrue(chain.invoked);
        assertNotNull(chain.principalAtRequest);
        assertEquals("local-admin", chain.principalAtRequest.userId());
        assertEquals("admin", chain.principalAtRequest.username());
        assertTrue(chain.principalAtRequest.isAdmin());
        assertEquals(ALL_ENABLED_CODES.size(), chain.principalAtRequest.permissions().size());
        assertTrue(chain.principalAtRequest.hasPermission("observe:mcp:call"));
        // SecurityContext 里同样有身份且 authorities 为权限码
        assertNotNull(chain.authenticationAtRequest);
        AuthPrincipal contextPrincipal = (AuthPrincipal) chain.authenticationAtRequest.getPrincipal();
        assertEquals("local-admin", contextPrincipal.userId());
        assertTrue(chain.authenticationAtRequest.getAuthorities().stream()
                .anyMatch(a -> "observe:mcp:call".equals(a.getAuthority())));
        // authorities 带 ROLE_ 角色码（hasRole('ROLE_ADMIN') 判断依赖它）
        List<String> localAuthorities = chain.authenticationAtRequest.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).toList();
        assertTrue(localAuthorities.contains("ROLE_ADMIN"));
        assertTrue(localAuthorities.contains("ROLE_USER"));
    }

    @Test
    void 免登模式带有效token且用户存在时用数据库身份() throws Exception {
        JwtTokenService jwt = jwtService(false);
        JwtAuthFilter filter = newFilter(false, jwt);
        AuthPrincipal dbPrincipal = new AuthPrincipal("42", "user1", "用户一",
                Set.of("USER"), Set.of("chat:chat:send"));
        when(permissionService.getGrant(42L))
                .thenReturn(new PermissionService.UserGrant(dbPrincipal,
                        List.of(new SimpleGrantedAuthority("ROLE_USER"),
                                new SimpleGrantedAuthority("chat:chat:send")), List.of()));
        String token = jwt.issue(new AuthPrincipal("42", "user1", "用户一", Set.of("USER"))).token();
        MockHttpServletRequest req = request("GET", "/observe/links");
        req.addHeader("Authorization", "Bearer " + token);

        runFilter(filter, req);

        assertNotNull(chain.principalAtRequest);
        assertEquals("42", chain.principalAtRequest.userId());
        assertEquals(Set.of("chat:chat:send"), chain.principalAtRequest.permissions());
        List<String> dbAuthorities = chain.authenticationAtRequest.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).toList();
        assertTrue(dbAuthorities.contains("ROLE_USER"), "grant 的 ROLE_ authority 要原样进 SecurityContext");
        assertTrue(dbAuthorities.contains("chat:chat:send"));
    }

    @Test
    void 免登模式带token但用户停用或不存在时无身份不回落localAdmin() throws Exception {
        JwtTokenService jwt = jwtService(false);
        JwtAuthFilter filter = newFilter(false, jwt);
        // 停用账号：grant = null。免登模式也不回落，避免停用账号在本地拿到管理员权限
        when(permissionService.getGrant(42L)).thenReturn(null);
        String token = jwt.issue(new AuthPrincipal("42", "ghost", "幽灵", Set.of("ADMIN"))).token();
        MockHttpServletRequest req = request("GET", "/console/overview");
        req.addHeader("Authorization", "Bearer " + token);

        runFilter(filter, req);

        assertTrue(chain.invoked);
        assertNull(chain.principalAtRequest);
        assertNull(chain.authenticationAtRequest);
    }

    @Test
    void 鉴权开启时身份与权限来自数据库而不是token() throws Exception {
        JwtTokenService jwt = jwtService(true);
        JwtAuthFilter filter = newFilter(true, jwt);
        // token 里带着 ADMIN 角色和一堆权限声明，但数据库里只是 USER + observe:link:view
        when(permissionService.getGrant(42L)).thenReturn(new PermissionService.UserGrant(
                new AuthPrincipal("42", "user1", "用户一", Set.of("USER"), Set.of("observe:link:view")),
                List.of(new SimpleGrantedAuthority("observe:link:view")), List.of()));
        String token = jwt.issue(new AuthPrincipal("42", "user1", "用户一",
                Set.of("ADMIN"), Set.of("system:user:list", "cache:manage"))).token();
        MockHttpServletRequest req = request("GET", "/observe/health");
        req.addHeader("Authorization", "Bearer " + token);

        runFilter(filter, req);

        assertNotNull(chain.principalAtRequest);
        assertEquals("42", chain.principalAtRequest.userId());
        assertEquals(Set.of("USER"), chain.principalAtRequest.roles());
        assertEquals(Set.of("observe:link:view"), chain.principalAtRequest.permissions());
        assertNotNull(chain.authenticationAtRequest);
        List<String> authorities = chain.authenticationAtRequest.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).toList();
        assertTrue(authorities.contains("observe:link:view"));
        assertFalse(authorities.contains("system:user:list"));
    }

    @Test
    void 鉴权开启无效token时无身份() throws Exception {
        JwtAuthFilter filter = newFilter(true, jwtService(true));
        MockHttpServletRequest req = request("GET", "/console/overview");
        req.addHeader("Authorization", "Bearer broken.token.value");

        runFilter(filter, req);

        assertTrue(chain.invoked);
        assertNull(chain.principalAtRequest);
        assertNull(chain.authenticationAtRequest);
    }

    @Test
    void 鉴权开启无token时无身份() throws Exception {
        JwtAuthFilter filter = newFilter(true, jwtService(true));

        runFilter(filter, request("GET", "/console/overview"));

        assertTrue(chain.invoked);
        assertNull(chain.principalAtRequest);
        assertNull(chain.authenticationAtRequest);
    }

    @Test
    void MCP服务身份已设置时不覆盖() throws Exception {
        JwtTokenService jwt = jwtService(true);
        JwtAuthFilter filter = newFilter(true, jwt);
        AuthPrincipal mcpPrincipal = new AuthPrincipal("mcp-api-key", "mcp-service", "MCP 服务",
                Set.of(), Set.of("observe:mcp:call"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                mcpPrincipal, null, List.of(new SimpleGrantedAuthority("observe:mcp:call"))));
        CurrentUserHolder.set(mcpPrincipal);

        runFilter(filter, request("POST", "/mcp"));

        assertTrue(chain.invoked);
        assertSame(mcpPrincipal, chain.principalAtRequest);
    }

    @Test
    void 匿名Authentication不视为已有身份() throws Exception {
        JwtAuthFilter filter = newFilter(false, jwtService(false));
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "k", "anonymous", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));

        runFilter(filter, request("GET", "/console/overview"));

        assertNotNull(chain.principalAtRequest);
        assertEquals("local-admin", chain.principalAtRequest.userId());
    }

    @Test
    void 请求结束后两个上下文都已清理() throws Exception {
        JwtAuthFilter filter = newFilter(false, jwtService(false));

        runFilter(filter, request("GET", "/chat"));

        assertNull(CurrentUserHolder.get());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
