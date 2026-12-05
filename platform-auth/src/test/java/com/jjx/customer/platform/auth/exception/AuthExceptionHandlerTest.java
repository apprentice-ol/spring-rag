package com.jjx.customer.platform.auth.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;

/**
 * 方法级安全异常出口（AuthExceptionHandler）的 JSON 断言：
 * AccessDeniedException → 403「没有权限执行该操作」，AuthenticationException → 401「未登录或登录已过期」。
 */
class AuthExceptionHandlerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void 方法级拒绝输出403JSON() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        new AuthExceptionHandler().handleAccessDenied(new MockHttpServletRequest("GET", "/system/roles"),
                response, new AccessDeniedException("Access Denied"));

        assertEquals(403, response.getStatus());
        assertTrue(response.getContentType().contains("application/json"));
        JsonNode body = MAPPER.readTree(response.getContentAsString());
        assertEquals(403, body.path("code").asInt());
        assertEquals("没有权限执行该操作", body.path("message").asText());
    }

    @Test
    void 登录态异常输出401JSON() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        new AuthExceptionHandler().handleAuthentication(new MockHttpServletRequest("GET", "/chat"),
                response, new BadCredentialsException("bad"));

        assertEquals(401, response.getStatus());
        JsonNode body = MAPPER.readTree(response.getContentAsString());
        assertEquals(401, body.path("code").asInt());
        assertEquals("未登录或登录已过期", body.path("message").asText());
    }
}
