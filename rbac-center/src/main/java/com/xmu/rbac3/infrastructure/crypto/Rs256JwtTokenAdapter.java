package com.xmu.rbac3.infrastructure.crypto;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * RS256 非对称签名最小化会话 JWT 签发、验签与 JWKS 公钥发布适配器。
 *
 * <p>严格遵循上游 {@code course-project-mgt} {@code AuthorityCodes} 规范：JWT 中绝不携带角色列表与权限码列表，
 * 仅携带 {@code sub}、{@code sessionId}、{@code aud}、{@code tokenVersion}、{@code jti}、{@code iat}、{@code exp}，
 * 保证后台撤权、继承变更与会话角色切换无需换发令牌即可实时生效。
 */
@Component
public class Rs256JwtTokenAdapter implements JwtTokenPort {

    private final String issuer;
    private final String kid;
    private final long ttlSeconds;
    private final RSAPrivateKey privateKey;
    private final RSAPublicKey publicKey;

    /**
     * 责任：生成或装载 2048-bit RSA 密钥对并初始化 JWT 发行参数。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）与保护变化（Protected Variations）。向 Servlet 与 WebFlux 双安全过滤链提供一致的验签能力。
     */
    public Rs256JwtTokenAdapter(
            @Value("${app.jwt.issuer:https://identity.rbac3.xmu.edu.cn}") String issuer,
            @Value("${app.jwt.kid:rbac3-rs256-v1}") String kid,
            @Value("${app.jwt.ttl-seconds:7200}") long ttlSeconds) {
        this.issuer = issuer;
        this.kid = kid;
        this.ttlSeconds = ttlSeconds;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            this.privateKey = (RSAPrivateKey) pair.getPrivate();
            this.publicKey = (RSAPublicKey) pair.getPublic();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("RSA-2048 unavailable", ex);
        }
    }

    /**
     * 责任：为目标系统会话签发 RS256 最小化访问令牌。
     *
     * <p>GRASP：信息专家（Information Expert）。绑定不可变 {@code subject}、独立 {@code sessionId}、目标系统 {@code aud} 与 {@code tokenVersion}。
     */
    @Override
    public IssuedAccessToken issueToken(
            String subject, long sessionId, String audienceSystemCode, long tokenVersion) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(ttlSeconds);
        String jti = UUID.randomUUID().toString();
        String jwt = Jwts.builder()
                .header().keyId(kid).and()
                .issuer(issuer)
                .subject(subject)
                .audience().add(audienceSystemCode).and()
                .id(jti)
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .claim("sessionId", sessionId)
                .claim("tokenVersion", tokenVersion)
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
        return new IssuedAccessToken(jwt, ttlSeconds, jti, exp);
    }

    /**
     * 责任：验证 RS256 签名、发行者与有效期并提取会话声明。
     *
     * <p>GRASP：信息专家（Information Expert）。明确区分令牌过期（{@code TOKEN_EXPIRED}）与签名篡改（{@code TOKEN_SIGNATURE_INVALID}）。
     */
    @Override
    public VerifiedJwtClaims parseAndVerify(String rawJwt) {
        if (rawJwt == null || rawJwt.isBlank()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "缺少 Bearer 访问令牌");
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(publicKey)
                    .requireIssuer(issuer)
                    .build()
                    .parseSignedClaims(rawJwt)
                    .getPayload();
            String aud = claims.getAudience() == null || claims.getAudience().isEmpty()
                    ? null
                    : claims.getAudience().iterator().next();
            Number sessionId = claims.get("sessionId", Number.class);
            Number tokenVer = claims.get("tokenVersion", Number.class);
            if (claims.getSubject() == null || aud == null || sessionId == null || tokenVer == null || claims.getId() == null) {
                throw new BusinessException(BusinessErrorCode.TOKEN_SIGNATURE_INVALID, "访问令牌声明不完整");
            }
            return new VerifiedJwtClaims(
                    claims.getSubject(),
                    sessionId.longValue(),
                    aud,
                    tokenVer.longValue(),
                    claims.getId(),
                    claims.getIssuedAt().toInstant(),
                    claims.getExpiration().toInstant());
        } catch (ExpiredJwtException ex) {
            throw new BusinessException(BusinessErrorCode.TOKEN_EXPIRED, "访问令牌已过期，请重新登录");
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.TOKEN_SIGNATURE_INVALID, "访问令牌签名无效");
        }
    }

    /**
     * 责任：按 RFC 7517 标准输出仅包含 RSA 公钥的 JWKS 结构。
     *
     * <p>GRASP：信息专家（Information Expert）。严格剥离私钥参数，仅供外部系统无状态离线验签。
     */
    @Override
    public Map<String, Object> publicJwks() {
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("use", "sig");
        jwk.put("alg", "RS256");
        jwk.put("kid", kid);
        jwk.put("n", base64UrlUnsigned(publicKey.getModulus()));
        jwk.put("e", base64UrlUnsigned(publicKey.getPublicExponent()));
        return Map.of("keys", List.of(jwk));
    }

    /**
     * 将 RSA 模数或指数转换为符合 RFC 7518 规范的无符号无填充 Base64URL 字符串（去掉正数大整数首字节符号零位）。
     */
    private static String base64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
