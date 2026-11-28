package com.fzl.gallery.security;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import javax.crypto.SecretKey;

import org.springframework.stereotype.Component;

import com.fzl.gallery.config.GalleryProperties;
import com.fzl.gallery.error.UnauthorizedException;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/**
 * JWT 签发与校验（jjwt 0.12.6）。
 *
 * <p>为什么是 JWT 而不是 session：图库前端大概率是 SPA / 移动端，跨域和无状态部署时
 * token 比 session cookie 省事。代价是**无法主动踢人**（token 签发后在 TTL 内一直有效），
 * 本项目的 TTL 是 12 小时，属于可接受范围；真要强制下线需再加 token 版本号。</p>
 *
 * <p>算法固定 HS256（对称）。RS256 的价值在于「验签方没有签发方的私钥」，本项目
 * 签发和验签是同一个进程，用对称密钥更简单也更快。</p>
 */
@Component
public class JwtService {

    private static final String CLAIM_USERNAME = "username";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_DISPLAY_NAME = "displayName";

    private final SecretKey key;
    private final GalleryProperties properties;

    public JwtService(GalleryProperties properties) {
        this.properties = properties;
        byte[] secretBytes = properties.getJwt().getSecret().getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            // 提前给出人话错误，而不是让 jjwt 在第一个登录请求时抛 WeakKeyException。
            throw new IllegalStateException(
                    "gallery.jwt.secret 至少需要 32 字节（256 bit），当前 " + secretBytes.length + " 字节");
        }
        this.key = Keys.hmacShaKeyFor(secretBytes);
    }

    /** 签发。subject 存 userId，其余信息放自定义 claim，避免每次请求都查库。 */
    public String issue(Long userId, String username, String displayName, String role) {
        Instant now = Instant.now();
        Instant expiry = now.plus(properties.getJwt().getTtl());
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim(CLAIM_USERNAME, username)
                .claim(CLAIM_DISPLAY_NAME, displayName)
                .claim(CLAIM_ROLE, role)
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(key)
                .compact();
    }

    /**
     * 校验并解析。
     *
     * @throws UnauthorizedException token 缺失/过期/签名不对/格式不对
     */
    public AuthPrincipal parse(String token) {
        if (token == null || token.isBlank()) {
            throw new UnauthorizedException("缺少访问令牌");
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            Long userId = Long.valueOf(claims.getSubject());
            String username = claims.get(CLAIM_USERNAME, String.class);
            String displayName = claims.get(CLAIM_DISPLAY_NAME, String.class);
            String role = claims.get(CLAIM_ROLE, String.class);
            return new AuthPrincipal(userId, username, displayName, role == null ? "USER" : role);
        } catch (ExpiredJwtException e) {
            // 过期单独提示：前端拿到 "登录已过期" 才知道该跳登录页，而不是显示"token 无效"。
            throw new UnauthorizedException("登录已过期，请重新登录");
        } catch (JwtException | IllegalArgumentException e) {
            throw new UnauthorizedException("访问令牌无效");
        }
    }

    /** 从 Authorization: Bearer xxx 里取出裸 token。 */
    public static String extractBearer(String header) {
        if (header == null) {
            return null;
        }
        String trimmed = header.trim();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).trim();
        }
        return null;
    }
}