package com.jjx.customer.platform.auth.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import com.jjx.customer.platform.common.auth.CurrentUserHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * MCP API Key 认证过滤器单测：未配 key 直通、正确 key 认证为只有 observe:mcp:call 的服务身份、
 * 错误 key / 无凭据 401 原文案、非 key 的 Bearer 放行交给 JwtAuthFilter、/mcp/admin/** 不处理、
 * 请求结束上下文清理。
 */
class McpApiKeyAuthenticationFilterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TEST_KEY = "test-mcp-key-001";

    /** 记录链上看到的身份；请求结束后两个上下文必然已被 finally 清空 */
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

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        CurrentUserHolder.clear();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        CurrentUserHolder.clear();
    }

    private MockHttpServletRequest mcpRequest(String method) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/rag/mcp");
        request.setContextPath("/api/rag");
        request.setServletPath("/mcp");
        return request;
    }

    private MockHttpServletResponse run(McpApiKeyAuthenticationFilter filter,
                                        MockHttpServletRequest request,
                                        CapturingChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void 未配置apiKey时访问mcp直接放行() throws Exception {
        McpApiKeyAuthenticationFilter filter = new McpApiKeyAuthenticationFilter("   ");
        CapturingChain chain = new CapturingChain();

        MockHttpServletResponse response = run(filter, mcpRequest("POST"), chain);

        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
        assertNull(chain.principalAtRequest);
    }

    @Test
    void 配置apiKey后非mcp路径直接放行且不设身份() throws Exception {
        McpApiKeyAuthenticationFilter filter = new McpApiKeyAuthenticationFilter(TEST_KEY);
        CapturingChain chain = new CapturingChain();
        MockHttpServletRequest chatReq = new MockHttpServletRequest("POST", "/api/rag/chat");
        chatReq.setContextPath("/api/rag");
        chatReq.setServletPath("/chat");

        MockHttpServletResponse response = run(filter, chatReq, chain);

        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
        assertNull(chain.principalAtRequest);
    }

    @Test
    void 配置apiKey后无头或错误Key返回401原文案() throws Exception {
        McpApiKeyAuthenticationFilter filter = new McpApiKeyAuthenticationFilter(TEST_KEY);

        // 不带任何凭据
        CapturingChain noHeaderChain = new CapturingChain();
        MockHttpServletResponse noHeaderResp = run(filter, mcpRequest("POST"), noHeaderChain);
        assertEquals(401, noHeaderResp.getStatus());
        assertTrue(noHeaderResp.getContentType().startsWith("application/json"));
        JsonNode noHeaderBody = MAPPER.readTree(noHeaderResp.getContentAsString());
        assertEquals(401, noHeaderBody.path("code").asInt());
        assertEquals("MCP 未授权访问：请提供有效的 Authorization Bearer 或 X-API-Key",
                noHeaderBody.path("message").asText());
        assertFalse(noHeaderChain.invoked);

        // X-API-Key 错误 → 401 且不再往下走
        CapturingChain wrongKeyChain = new CapturingChain();
        MockHttpServletRequest wrongKeyReq = mcpRequest("POST");
        wrongKeyReq.addHeader("X-API-Key", "wrong-key");
        MockHttpServletResponse wrongKeyResp = run(filter, wrongKeyReq, wrongKeyChain);
        assertEquals(401, wrongKeyResp.getStatus());
        assertFalse(wrongKeyChain.invoked);

        // Bearer 不等于 key 但可能是平台 JWT → 放行且不设身份（交给 JwtAuthFilter）
        CapturingChain jwtLikeChain = new CapturingChain();
        MockHttpServletRequest jwtLikeReq = mcpRequest("POST");
        jwtLikeReq.addHeader("Authorization", "Bearer some.platform.jwt");
        MockHttpServletResponse jwtLikeResp = run(filter, jwtLikeReq, jwtLikeChain);
        assertEquals(200, jwtLikeResp.getStatus());
        assertTrue(jwtLikeChain.invoked);
        assertNull(jwtLikeChain.principalAtRequest);
        assertNull(jwtLikeChain.authenticationAtRequest);
    }

    @Test
    void 正确XApiKey认证为服务身份只有observeMcpCall() throws Exception {
        McpApiKeyAuthenticationFilter filter = new McpApiKeyAuthenticationFilter(TEST_KEY);
        CapturingChain chain = new CapturingChain();
        MockHttpServletRequest request = mcpRequest("POST");
        request.addHeader("X-API-Key", " " + TEST_KEY + " ");

        MockHttpServletResponse response = run(filter, request, chain);

        assertEquals(200, response.getStatus());
        assertTrue(chain.invoked);
        assertNotNull(chain.principalAtRequest);
        assertEquals("mcp-api-key", chain.principalAtRequest.userId());
        assertEquals("mcp-service", chain.principalAtRequest.username());
        assertEquals(0, chain.principalAtRequest.roles().size());
        assertEquals(1, chain.principalAtRequest.permissions().size());
        assertTrue(chain.principalAtRequest.hasPermission("observe:mcp:call"));
        assertNotNull(chain.authenticationAtRequest);
        assertEquals(1, chain.authenticationAtRequest.getAuthorities().size());
        assertEquals("observe:mcp:call",
                chain.authenticationAtRequest.getAuthorities().iterator().next().getAuthority());
    }

    @Test
    void 等于key的Bearer同样认证为服务身份() throws Exception {
        McpApiKeyAuthenticationFilter filter = new McpApiKeyAuthenticationFilter(TEST_KEY);
        CapturingChain chain = new CapturingChain();
        MockHttpServletRequest request = mcpRequest("GET");
        request.addHeader("Authorization", "Bearer " + TEST_KEY);

        run(filter, request, chain);

        assertTrue(chain.invoked);
        assertNotNull(chain.principalAtRequest);
        assertEquals("mcp-api-key", chain.principalAtRequest.userId());
        assertNotNull(chain.authenticationAtRequest);
    }

    @Test
    void 管理台mcpAdmin路径不受apiKey管控() throws Exception {
        McpApiKeyAuthenticationFilter filter = new McpApiKeyAuthenticationFilter(TEST_KEY);

        // 无凭据也不拦：/mcp/admin/** 走 JWT 的 observe:mcp:admin 权限
        CapturingChain toolsChain = new CapturingChain();
        MockHttpServletRequest toolsReq = new MockHttpServletRequest("GET", "/api/rag/mcp/admin/tools");
        toolsReq.setContextPath("/api/rag");
        toolsReq.setServletPath("/mcp/admin/tools");
        MockHttpServletResponse toolsResp = run(filter, toolsReq, toolsChain);
        assertEquals(200, toolsResp.getStatus());
        assertTrue(toolsChain.invoked);
        assertNull(toolsChain.principalAtRequest);

        // 相邻前缀 /mcp-admin、/mcp-status 不是 MCP 端点
        CapturingChain similarChain = new CapturingChain();
        MockHttpServletRequest similarReq = new MockHttpServletRequest("GET", "/api/rag/mcp-status");
        similarReq.setContextPath("/api/rag");
        similarReq.setServletPath("/mcp-status");
        MockHttpServletResponse similarResp = run(filter, similarReq, similarChain);
        assertEquals(200, similarResp.getStatus());
        assertTrue(similarChain.invoked);
    }

    @Test
    void 请求结束后两个上下文都已清理() throws Exception {
        McpApiKeyAuthenticationFilter filter = new McpApiKeyAuthenticationFilter(TEST_KEY);
        CapturingChain chain = new CapturingChain();
        MockHttpServletRequest request = mcpRequest("POST");
        request.addHeader("X-API-Key", TEST_KEY);

        run(filter, request, chain);

        assertNull(CurrentUserHolder.get());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
