package com.jjx.customer.platform.auth.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jjx.customer.platform.common.auth.AuthPrincipal;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.jjx.customer.platform.auth.properties.AuthProperties;

/**
 * 零重型依赖的 HS256 JWT 服务：纯 JDK {@code javax.crypto.Mac} 实现标准三段式 token，
 * 不引 Spring Security / jjwt（避免打断现有 SSE / MCP / Knife4j 链路）。
 *
 * <p>签名密钥优先取 {@code rag.auth.jwt-secret}；未配置时用 {@link SecureRandom} 生成
 * 32 字节进程级随机密钥兜底（重启即全量登出，鉴权已开启时会 warn 提示生产应配固定密钥）。
 * 验签用 {@code MessageDigest.isEqual} 常量时间比对，防逐字节试探签名；任何解析失败一律
 * 返回 {@code Optional.empty()}，不向外泄露失败细节。</p>
 */
@Slf4j
@Component
public class JwtTokenService {

    private static final String HS256_ALG = "HmacSHA256";
    private static final String JWT_HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final Base64.Encoder B64URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64URL_DECODER = Base64.getUrlDecoder();

    private final AuthProperties authProperties;
    private final ObjectMapper objectMapper;
    private final SecretKey signingKey;

    public JwtTokenService(AuthProperties authProperties, ObjectMapper objectMapper) {
        this.authProperties = authProperties;
        this.objectMapper = objectMapper;
        this.signingKey = resolveSigningKey(authProperties);
    }

    /** 签发结果：token 本体 + 过期时间（前端据此展示登录态有效期） */
    public record IssuedToken(String token, Instant expiresAt) {
    }

    /** 为认证主体签发 HS256 JWT（payload：sub/username/displayName/roles/iat/exp） */
    public IssuedToken issue(AuthPrincipal principal) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds((long) authProperties.getTokenTtlMinutes() * 60L);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", principal.userId());
        payload.put("username", principal.username());
        payload.put("displayName", principal.displayName());
        payload.put("roles", principal.roles());
        payload.put("iat", now.getEpochSecond());
        payload.put("exp", expiresAt.getEpochSecond());

        String signingInput = B64URL_ENCODER.encodeToString(JWT_HEADER_JSON.getBytes(StandardCharsets.UTF_8))
                + "." + B64URL_ENCODER.encodeToString(toJsonBytes(payload));
        String signature = B64URL_ENCODER.encodeToString(hmacSha256(signingInput));
        return new IssuedToken(signingInput + "." + signature, expiresAt);
    }

    /**
     * 验签 + 过期校验 + 还原认证主体；结构非法 / 签名不符 / 已过期 / 解析失败一律 empty。
     */
    public Optional<AuthPrincipal> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            byte[] expected = hmacSha256(parts[0] + "." + parts[1]);
            byte[] actual = B64URL_DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                return Optional.empty();
            }
            JsonNode payload = objectMapper.readTree(B64URL_DECODER.decode(parts[1]));
            long exp = payload.path("exp").asLong(0L);
            if (exp <= 0L || Instant.now().getEpochSecond() >= exp) {
                return Optional.empty();
            }

            Set<String> roles = new HashSet<>();
            JsonNode rolesNode = payload.path("roles");
            if (rolesNode.isArray()) {
                for (JsonNode roleNode : rolesNode) {
                    roles.add(roleNode.asText());
                }
            }
            AuthPrincipal principal = new AuthPrincipal(
                    payload.path("sub").asText(""),
                    payload.path("username").asText(""),
                    payload.path("displayName").asText(""),
                    roles);
            return Optional.of(principal);
        } catch (Exception e) {
            // 篡改 / 非法编码 / payload 缺字段等都走这里：对外统一表现为未登录
            log.debug("JWT 校验失败: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private SecretKey resolveSigningKey(AuthProperties props) {
        String secret = props.getJwtSecret();
        if (secret == null || secret.isBlank()) {
            // 未配置密钥时进程内随机兜底：本地免登模式无所谓，enabled=true 下重启会踢掉所有登录态
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            if (props.isEnabled()) {
                log.warn("rag.auth.jwt-secret 未配置，已生成进程级随机密钥（重启后所有登录态失效）；"
                        + "生产环境应通过环境变量 RAG_AUTH_JWT_SECRET 配置固定密钥");
            }
            return new SecretKeySpec(random, HS256_ALG);
        }
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HS256_ALG);
    }

    /** Mac 实例非线程安全，按次创建（开销可忽略）；密钥/算法在构造期已固定，运行期不会失败 */
    private byte[] hmacSha256(String input) {
        try {
            Mac mac = Mac.getInstance(HS256_ALG);
            mac.init(signingKey);
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HS256 签名失败: " + e.getMessage(), e);
        }
    }

    private byte[] toJsonBytes(Object value) {
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JWT payload 序列化失败: " + e.getMessage(), e);
        }
    }
}
