package com.jjx.securitytest;


import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jjx.customer.platform.auth.config.SecurityConfig;
import com.jjx.customer.platform.auth.model.dto.PermissionNode;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.JwtTokenService;
import com.jjx.customer.platform.auth.service.PermissionService;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 真实过滤链集成测试（@WebMvcTest 切片，鉴权开启）：SecurityConfig + JwtTokenService +
 * AuthExceptionHandler + 探针控制器一起跑，验证注解生效——匿名 401、缺权限 403 且 code=403、
 * 有权限 200、公开路径匿名 200、无效 token 401。
 */
@WebMvcTest(controllers = ProbeController.class)
@Import({SecurityConfig.class, JwtTokenService.class,
        com.jjx.customer.platform.auth.exception.AuthExceptionHandler.class,
        com.jjx.customer.platform.auth.controller.SystemController.class})
@EnableConfigurationProperties(AuthProperties.class)
@TestPropertySource(properties = {
        "rag.auth.enabled=true",
        "rag.auth.jwt-secret=webmvc-test-secret"
})
class SecurityProtectedRouteWebMvcTest {

    @MockitoBean
    private PermissionService permissionService;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenService jwtTokenService;

    private String tokenFor(String username, Set<String> permissions) {
        return jwtTokenService.issue(new AuthPrincipal("42", username, "测试用户",
                Set.of("USER"), permissions)).token();
    }

    /** 与 PermissionService 真实装配一致：authorities = ROLE_<角色码> + 权限码（JwtAuthFilter 原样透传） */
    private PermissionService.UserGrant grantFor(String username, Set<String> permissions) {
        AuthPrincipal principal = new AuthPrincipal("42", username, "测试用户", Set.of("USER"), permissions);
        List<org.springframework.security.core.authority.SimpleGrantedAuthority> authorities = new java.util.ArrayList<>();
        for (String role : principal.roles()) {
            authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role));
        }
        for (String code : permissions) {
            authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority(code));
        }
        return new PermissionService.UserGrant(principal, authorities, List.of());
    }

    @Test
    void 匿名访问受保护路径返回401JSON() throws Exception {
        mockMvc.perform(get("/observe/links"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("未登录或登录已过期"));
    }

    @Test
    void 缺权限的登录用户返回403JSON() throws Exception {
        when(permissionService.getGrant(42L)).thenReturn(
                grantFor("bob", Set.of("system:user:list")));

        mockMvc.perform(get("/console/overview")
                        .header("Authorization", "Bearer " + tokenFor("bob", Set.of())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("没有权限执行该操作"));
    }

    @Test
    void 带权限的用户返回200() throws Exception {
        when(permissionService.getGrant(42L)).thenReturn(
                grantFor("alice", Set.of("observe:link:view", "observe:console:view")));

        mockMvc.perform(get("/observe/links")
                        .header("Authorization", "Bearer " + tokenFor("alice",
                                Set.of("observe:link:view"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traceUrl").isNotEmpty());
    }

    @Test
    void 公开路径匿名放行() throws Exception {
        mockMvc.perform(get("/ping/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void 无效token返回401() throws Exception {
        mockMvc.perform(get("/console/overview").header("Authorization", "Bearer broken.token.value"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void 权限点树登录用户可读() throws Exception {
        when(permissionService.getGrant(42L)).thenReturn(
                grantFor("alice", Set.of("observe:link:view", "system:user:list")));
        when(permissionService.permissionTree()).thenReturn(List.of(
                new PermissionNode(1L, 0L, "DIR", "chat", "对话台", 10, 1, List.of())));

        mockMvc.perform(get("/system/permissions")
                        .header("Authorization", "Bearer " + tokenFor("alice",
                                Set.of("observe:link:view", "system:user:list"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("chat"));
    }
}
