package com.jjx.customer.platform.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jjx.customer.platform.auth.model.dto.LoginPrefill;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.auth.service.LoginPrefillService;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * SystemBootstrapController 单测：登录预填开启时 bootstrap 带上普通用户账号密码（登录页默认填写用），
 * 没开启时不带这个字段。
 */
class SystemBootstrapControllerTest {

    private StaticApplicationContext applicationContext;
    private LoginPrefillService loginPrefillService;
    private SystemBootstrapController controller;

    @BeforeEach
    void setUp() {
        // 真实的空容器：没有各模块的 Bean，模块探测全部按「未启用」处理
        applicationContext = new StaticApplicationContext();
        applicationContext.refresh();
        loginPrefillService = mock(LoginPrefillService.class);
        controller = new SystemBootstrapController(applicationContext, new AuthProperties(), loginPrefillService);
        ReflectionTestUtils.setField(controller, "appName", "customer-platform");
        ReflectionTestUtils.setField(controller, "contextPath", "/api/rag");
    }

    @AfterEach
    void tearDown() {
        applicationContext.close();
    }

    @Test
    void 登录预填开启时带上普通用户账号密码() {
        when(loginPrefillService.current()).thenReturn(Optional.of(new LoginPrefill("user", "Prefill-Pass-1")));

        Map<String, Object> body = controller.bootstrap();

        Object loginPrefill = body.get("loginPrefill");
        assertInstanceOf(Map.class, loginPrefill, "应下发 loginPrefill 对象");
        Map<?, ?> account = (Map<?, ?>) loginPrefill;
        assertEquals("user", account.get("username"));
        assertEquals("Prefill-Pass-1", account.get("password"));
    }

    @Test
    void 登录预填关闭时不带该字段() {
        when(loginPrefillService.current()).thenReturn(Optional.empty());

        Map<String, Object> body = controller.bootstrap();

        assertFalse(body.containsKey("loginPrefill"));
        assertEquals("/api/rag/mcp", body.get("mcpEndpoint"));
    }
}
