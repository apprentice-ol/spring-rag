package com.jjx.securitytest;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jjx.customer.platform.auth.config.SecurityConfig;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.JwtTokenService;
import com.jjx.customer.platform.auth.service.PermissionService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 免登模式（rag.auth.enabled=false）的真实过滤链切片：匿名访问受保护路径放行，
 * 且 CurrentUserHolder 里是 local-admin（业务代码按身份取数不受影响）。
 */
@WebMvcTest(controllers = ProbeController.class)
@Import({SecurityConfig.class, JwtTokenService.class,
        com.jjx.customer.platform.auth.exception.AuthExceptionHandler.class})
@EnableConfigurationProperties(AuthProperties.class)
@TestPropertySource(properties = "rag.auth.enabled=false")
class AuthDisabledFreeLoginWebMvcTest {

    @MockitoBean
    private PermissionService permissionService;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        // local-admin 的权限 = sys_permission 全部启用权限点（mock 目录）
        org.mockito.Mockito.when(permissionService.allEnabledPermissionCodes())
                .thenReturn(java.util.List.of("chat:chat:send", "observe:console:view", "observe:link:view"));
    }

    @Test
    void 匿名访问受保护路径放行且身份是localAdmin() throws Exception {
        mockMvc.perform(get("/console/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentUserId").value("local-admin"));
    }

    @Test
    void 公开路径照常放行() throws Exception {
        mockMvc.perform(get("/ping/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
