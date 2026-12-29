package com.travel.planner.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * JWT 签发与校验：HS256 对称密钥，载荷仅放 username + role。
 * <p>
 * 密钥来自 travel.jwt.secret（环境变量 JWT_SECRET），默认开发值在生产必须替换。
 * 支持两种输入：Base64 串（推荐）或普通 UTF-8 文本（长度不足 32 字节会补齐哈希）。
 */
@Component
public class JwtUtil {

    private static final Logger log = LoggerFactory.getLogger(JwtUtil.class);
    static final String DEFAULT_DEV_SECRET = "ai-travel-planner-dev-secret-change-me-2026";
    private static final java.util.Set<String> FORBIDDEN_PROD_SECRETS = java.util.Set.of(
            DEFAULT_DEV_SECRET,
            "change-me-in-production-at-least-32-bytes",
            "your-jwt-secret-here"
    );

    /** 解析后的 JWT 身份载荷（用户名 + 角色 + 会话版本号）。 */
    public record JwtPrincipal(String username, String role, int tokenVersion) {
        public JwtPrincipal(String username, String role) {
            this(username, role, 0);
        }
    }

    private final SecretKey key;
    private final long expirationMs;

    public JwtUtil(String secret, long expirationMs) {
        this(secret, expirationMs, null);
    }

    @Autowired
    public JwtUtil(@Value("${travel.jwt.secret:" + DEFAULT_DEV_SECRET + "}") String secret,
                   @Value("${travel.jwt.expiration-ms:86400000}") long expirationMs,
                   Environment environment) {
        boolean isProd = environment != null && Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p));
        String trimmed = secret == null ? "" : secret.trim();
        boolean isWeak = trimmed.isEmpty()
                || trimmed.length() < 32
                || FORBIDDEN_PROD_SECRETS.contains(trimmed)
                || trimmed.toLowerCase(Locale.ROOT).contains("change-me");
        if (isWeak) {
            if (isProd) {
                throw new IllegalStateException("生产环境必须配置高强度随机 JWT_SECRET（>=32 字节且禁止占位符）");
            }
            log.warn("当前正在使用默认开发 JWT 密钥，请勿在生产环境直接使用");
        }
        String effectiveSecret = (secret == null || secret.isBlank()) ? DEFAULT_DEV_SECRET : secret;
        this.expirationMs = expirationMs;
        byte[] bytes;
        try {
            bytes = Decoders.BASE64.decode(effectiveSecret);
        } catch (Exception e) {
            bytes = effectiveSecret.getBytes(StandardCharsets.UTF_8);
        }
        // HS256 要求密钥 >= 256 bit；短密钥用 SHA-256 摘要补足到 32 字节
        if (bytes.length < 32) {
            try {
                bytes = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 不可用", e);
            }
        }
        this.key = Keys.hmacShaKeyFor(bytes);
    }

    /** 签发 token：subject=username，claim 携带 role 与 tv=0。 */
    public String generate(String username, String role) {
        return generate(username, role, 0);
    }

    /** 签发 token：subject=username，claim 携带 role 与 tokenVersion（用于改密/封禁/降权吊销）。 */
    public String generate(String username, String role, int tokenVersion) {
        Instant now = Instant.now();
        String normalizedRole = normalizeRole(role);
        return Jwts.builder()
                .subject(username)
                .claims(Map.of("role", normalizedRole, "tv", tokenVersion))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusMillis(expirationMs)))
                .signWith(key)
                .compact();
    }

    /** 解析并校验 token，返回用户名、角色与会话版本号；签名无效 / 过期抛异常。 */
    public JwtPrincipal parse(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        String username = claims.getSubject();
        String role = normalizeRole(claims.get("role", String.class));
        Object tvObj = claims.get("tv");
        int tv = (tvObj instanceof Number n) ? n.intValue() : 0;
        return new JwtPrincipal(username, role, tv);
    }

    /** 解析并校验 token，返回 username；签名无效 / 过期抛异常。 */
    public String parseUsername(String token) {
        return parse(token).username();
    }

    private static String normalizeRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return "USER";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper.substring(5) : upper;
    }
}
