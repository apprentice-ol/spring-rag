package com.jjx.securitytest;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jjx.customer.platform.auth.config.SecurityConfig;
import com.jjx.customer.platform.auth.filter.McpToolCallAuthorizationFilter;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.JwtTokenService;
import com.jjx.customer.platform.auth.service.PermissionService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 真实过滤链上的 /mcp 工具级授权（@WebMvcTest 切片，鉴权开启）。
 *
 * <p><b>为什么值得测</b>：工具过滤器的单测是直接 new 出来调用的，把 SecurityConfig 里挂链那一行删掉，
 * 没有任何单测会变红。这里让请求真的穿过安全链，验证三件事——过滤器确实挂上了；挂在 JwtAuthFilter 之后
 * （拿得到身份，否则有看板权限的人也会被拦）；读不懂的请求体在真实链上也是 400，不是放行。</p>
 *
 * <p>切片里没有 MCP 路由，放行的请求最终落到 404：只要不是 403 / 400，就说明工具过滤器放行了。</p>
 *
 * <p>第三轮终审补的三条：匿名请求拿到的是路径规则的 401（不是工具过滤器的 403 / 400），
 * 证明鉴权生效前没有环节读请求体；超过上限的请求体在真实链上是 413。</p>
 */
@WebMvcTest(controllers = ProbeController.class)
@Import({SecurityConfig.class, JwtTokenService.class,
        com.jjx.customer.platform.auth.exception.AuthExceptionHandler.class})
@EnableConfigurationProperties(AuthProperties.class)
@TestPropertySource(properties = {
        "rag.auth.enabled=true",
        "rag.auth.jwt-secret=webmvc-test-secret"
})
class McpToolAuthorizationChainWebMvcTest {

    private static final String CALL_AUTHORITY = "observe:mcp:call";
    private static final String DASHBOARD_AUTHORITY = "observe:dashboard:view";

    @MockitoBean
    private PermissionService permissionService;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenService jwtTokenService;

    private String tokenFor(Set<String> permissions) {
        return jwtTokenService.issue(new AuthPrincipal("42", "tester", "测试用户",
                Set.of("USER"), permissions)).token();
    }

    /** 与 PermissionService 真实装配一致：authorities = ROLE_<角色码> + 权限码（JwtAuthFilter 原样透传） */
    private void grantFor(Set<String> permissions) {
        AuthPrincipal principal = new AuthPrincipal("42", "tester", "测试用户", Set.of("USER"), permissions);
        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        for (String role : principal.roles()) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
        }
        for (String code : permissions) {
            authorities.add(new SimpleGrantedAuthority(code));
        }
        when(permissionService.getGrant(42L))
                .thenReturn(new PermissionService.UserGrant(principal, authorities, List.of()));
    }

    private static String toolCall(String toolName) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + toolName + "\",\"arguments\":{\"windowMinutes\":5}}}";
    }

    private String bearerFor(Set<String> permissions) {
        return "Bearer " + tokenFor(permissions);
    }

    @Test
    void 普通用户经安全链调oo工具是403() throws Exception {
        grantFor(Set.of(CALL_AUTHORITY));

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearerFor(Set.of(CALL_AUTHORITY)))
                        .content(toolCall("oo_search_logs")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("没有权限执行该操作"));
    }

    @Test
    void 有看板权限的用户经安全链调oo工具不被工具过滤器拦() throws Exception {
        Set<String> permissions = Set.of(CALL_AUTHORITY, DASHBOARD_AUTHORITY);
        grantFor(permissions);

        // 404 = 放行后切片里没有 MCP 路由。工具过滤器若挂在 JwtAuthFilter 之前，这里读不到身份，会是 403
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearerFor(permissions))
                        .content(toolCall("oo_search_logs")))
                .andExpect(status().isNotFound());
    }

    @Test
    void 普通用户经安全链调knowledge工具不被工具过滤器拦() throws Exception {
        grantFor(Set.of(CALL_AUTHORITY));

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearerFor(Set.of(CALL_AUTHORITY)))
                        .content(toolCall("knowledge_retrieve")))
                .andExpect(status().isNotFound());
    }

    @Test
    void 读不懂的请求体在真实链上是400不是放行() throws Exception {
        grantFor(Set.of(CALL_AUTHORITY));
        // 第二轮终审的绕过用例：id 里一个原始 0xFF 字节，按 Latin-1 写入（字符码 = 字节值）
        byte[] body = ("{\"jsonrpc\":\"2.0\",\"id\":\"a\u00FFb\",\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"oo_service_health_summary\",\"arguments\":{\"windowMinutes\":5}}}")
                .getBytes(StandardCharsets.ISO_8859_1);

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearerFor(Set.of(CALL_AUTHORITY)))
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("请求体不是合法的 JSON-RPC 消息"));
    }

    @Test
    void 没有mcp调用权限的用户在路径规则上就是403() throws Exception {
        Set<String> permissions = Set.of("chat:chat:send");
        grantFor(permissions);

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearerFor(permissions))
                        .content(toolCall("knowledge_retrieve")))
                .andExpect(status().isForbidden());
    }

    @Test
    void 匿名请求调oo工具是路径规则的401而不是工具过滤器的403() throws Exception {
        // 第三轮终审前：工具过滤器排在路径规则之前，匿名请求的请求体先被它读出来判权，回的是它自己的 403。
        // 现在匿名请求不读请求体、原样进链，由路径规则拒绝——鉴权生效之前不再有任何环节碰请求体
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toolCall("oo_search_logs")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void 匿名请求带畸形请求体同样是路径规则的401而不是400() throws Exception {
        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("not a json-rpc payload".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void 超过上限的请求体在真实链上是413() throws Exception {
        Set<String> permissions = Set.of(CALL_AUTHORITY, DASHBOARD_AUTHORITY);
        grantFor(permissions);

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearerFor(permissions))
                        .content(new byte[McpToolCallAuthorizationFilter.MAX_BODY_BYTES + 1]))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value(413))
                .andExpect(jsonPath("$.message").value("请求体过大"));
    }
}
