package com.jjx.customer.platform.auth.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.auth.properties.AuthProperties;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtTokenServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JwtTokenService newService(String secret, int ttlMinutes) {
        AuthProperties props = new AuthProperties();
        props.setJwtSecret(secret);
        props.setTokenTtlMinutes(ttlMinutes);
        return new JwtTokenService(props, MAPPER);
    }

    @Test
    void 签发后验签还原主体与过期时间() {
        JwtTokenService service = newService("unit-test-secret", 10);
        JwtTokenService.IssuedToken issued =
                service.issue(new AuthPrincipal("u1", "user1", "用户一", Set.of("USER")));

        assertEquals(3, issued.token().split("\\.").length);
        assertTrue(issued.expiresAt().isAfter(Instant.now()));

        Optional<AuthPrincipal> verified = service.verify(issued.token());
        assertTrue(verified.isPresent());
        assertEquals("u1", verified.get().userId());
        assertEquals("user1", verified.get().username());
        assertEquals("用户一", verified.get().displayName());
        assertTrue(verified.get().hasRole("USER"));
        assertFalse(verified.get().isAdmin());
    }

    @Test
    void 篡改payload或签名后验签拒绝() {
        JwtTokenService service = newService("unit-test-secret", 10);
        String token = service.issue(new AuthPrincipal("u1", "user1", "用户一", Set.of("ADMIN"))).token();
        String[] parts = token.split("\\.");

        assertTrue(service.verify(parts[0] + "." + parts[1] + "x." + parts[2]).isEmpty());
        assertTrue(service.verify(parts[0] + "." + parts[1] + ".AAAA" + parts[2].substring(4)).isEmpty());
        assertTrue(service.verify(parts[0] + "x." + parts[1] + "." + parts[2]).isEmpty());
    }

    @Test
    void 换密钥签发的token验签拒绝() {
        String token = newService("secret-a", 10)
                .issue(new AuthPrincipal("u1", "user1", "用户一", Set.of("USER"))).token();
        assertTrue(newService("secret-b", 10).verify(token).isEmpty());
    }

    @Test
    void 过期token验签拒绝() {
        JwtTokenService service = newService("unit-test-secret", 0);
        String token = service.issue(new AuthPrincipal("u1", "user1", "用户一", Set.of("USER"))).token();
        assertTrue(service.verify(token).isEmpty());
    }

    @Test
    void 非法结构一律返回empty() {
        JwtTokenService service = newService("unit-test-secret", 10);
        assertTrue(service.verify(null).isEmpty());
        assertTrue(service.verify("").isEmpty());
        assertTrue(service.verify("   ").isEmpty());
        assertTrue(service.verify("not-a-jwt").isEmpty());
        assertTrue(service.verify("a.b").isEmpty());
    }

    @Test
    void 未配置密钥时进程内随机密钥自洽且互不相通() {
        JwtTokenService service = newService("", 10);
        String token = service.issue(new AuthPrincipal("u1", "user1", "用户一", Set.of("ADMIN"))).token();

        Optional<AuthPrincipal> verified = service.verify(token);
        assertTrue(verified.isPresent());
        assertTrue(verified.get().isAdmin());
        // 另一个实例拿到的是不同的随机密钥，必然拒绝
        assertTrue(newService("", 10).verify(token).isEmpty());
    }
}
