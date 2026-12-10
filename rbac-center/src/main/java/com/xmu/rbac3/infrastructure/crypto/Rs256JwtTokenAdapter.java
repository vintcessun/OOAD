package com.xmu.rbac3.infrastructure.crypto;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.IssuedAccessToken;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.VerifiedJwtClaims;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Header;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import java.math.BigInteger;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * RS256 非对称签名最小化会话 JWT 签发、多密钥轮换验签与 JWKS 公钥发布适配器。
 *
 * <p>安全边界设计：
 * <ul>
 *   <li>生产环境必须显式配置 PKCS#8 私钥与 X.509 公钥；Java 代码层默认 {@code allowEphemeralKey = false}，
 *       未配置持久密钥且未显式允许临时演示密钥时在容器启动期直接失败；</li>
 *   <li>本地 H2 演示模式显式开启 {@code allow-ephemeral-key = true} 时，自动将 {@code kid} 绑定到公钥 SHA-256 指纹后缀，
 *       杜绝重启或多实例因固定 {@code kid} 导致下游 JWKS 验签缓存错配；</li>
 *   <li>支持通过 {@code previous-public-keys}（{@code oldKid=pemOrBase64;...}）配置历史轮换公钥，按 JWT Header {@code kid} 路由验签并在 JWKS 中并列发布；</li>
 *   <li>严格遵循最小化令牌规范：JWT 中绝不携带角色列表与权限码列表，仅携带 {@code sub}、{@code sessionId}、{@code aud}、{@code tokenVersion}、{@code jti}。</li>
 * </ul>
 */
@Component
public class Rs256JwtTokenAdapter implements JwtTokenPort {

    private static final Logger LOG = LoggerFactory.getLogger(Rs256JwtTokenAdapter.class);

    private final String issuer;
    private final String activeKid;
    private final long ttlSeconds;
    private final RSAPrivateKey privateKey;
    private final RSAPublicKey activePublicKey;
    private final Map<String, RSAPublicKey> verificationKeysByKid;

    /**
     * 装载持久配置 RSA 密钥对（或在显式允许演示模式时生成指纹绑定 {@code kid} 的 2048-bit 临时密钥对）并初始化多公钥轮换表。
     *
     * <p>职责：在启动期强制核验非对称密钥配置完整性，阻断生产环境无意回退内存随机密钥的风险。
     * <p>GRASP：纯虚构（Pure Fabrication）与保护变化（Protected Variations）。将密钥材料加载、{@code kid} 轮换定位与 RFC 7517 JWKS 导出封装在密码学适配器内。
     *
     * @param issuer                 JWT 签发者标识（{@code iss}）
     * @param configuredKid          当前活跃签名密钥基础标识（{@code kid}）
     * @param ttlSeconds             访问令牌有效秒数
     * @param allowEphemeralKey      是否允许在未提供持久密钥对时生成单机演示用临时 RSA 密钥对（代码默认 {@code false}）
     * @param privateKeyPem          PKCS#8 格式 PEM 或 Base64 编码的当前活跃 RSA 私钥
     * @param publicKeyPem           X.509 格式 PEM 或 Base64 编码的当前活跃 RSA 公钥
     * @param previousPublicKeysSpec 分号分隔的历史轮换公钥列表（格式：{@code kid1=pemOrBase64;kid2=pemOrBase64}）
     */
    public Rs256JwtTokenAdapter(
            @Value("${app.jwt.issuer:https://identity.rbac3.xmu.edu.cn}") String issuer,
            @Value("${app.jwt.kid:rbac3-rs256-v1}") String configuredKid,
            @Value("${app.jwt.ttl-seconds:7200}") long ttlSeconds,
            @Value("${app.jwt.allow-ephemeral-key:false}") boolean allowEphemeralKey,
            @Value("${app.jwt.private-key-pem:}") String privateKeyPem,
            @Value("${app.jwt.public-key-pem:}") String publicKeyPem,
            @Value("${app.jwt.previous-public-keys:}") String previousPublicKeysSpec) {
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalStateException("app.jwt.issuer must not be blank");
        }
        if (configuredKid == null || configuredKid.isBlank()) {
            throw new IllegalStateException("app.jwt.kid must not be blank");
        }
        if (ttlSeconds <= 0) {
            throw new IllegalStateException("app.jwt.ttl-seconds must be positive");
        }
        this.issuer = issuer.trim();
        this.ttlSeconds = ttlSeconds;

        boolean hasPriv = privateKeyPem != null && !privateKeyPem.isBlank();
        boolean hasPub = publicKeyPem != null && !publicKeyPem.isBlank();
        if (hasPriv != hasPub) {
            throw new IllegalStateException(
                    "Both app.jwt.private-key-pem and app.jwt.public-key-pem must be configured together");
        }

        Map<String, RSAPublicKey> keyMap = new LinkedHashMap<>();
        if (hasPriv) {
            this.privateKey = parsePkcs8PrivateKey(privateKeyPem);
            this.activePublicKey = parseX509PublicKey(publicKeyPem);
            this.activeKid = configuredKid.trim();
            keyMap.put(this.activeKid, this.activePublicKey);
        } else {
            if (!allowEphemeralKey) {
                throw new IllegalStateException(
                        "RSA signing keypair is not configured (app.jwt.private-key-pem / public-key-pem) "
                                + "and app.jwt.allow-ephemeral-key is false");
            }
            KeyPair pair = generateRsa2048KeyPair();
            this.privateKey = (RSAPrivateKey) pair.getPrivate();
            this.activePublicKey = (RSAPublicKey) pair.getPublic();
            this.activeKid = configuredKid.trim() + "-ephemeral-" + publicKeyThumbprintHex(this.activePublicKey);
            keyMap.put(this.activeKid, this.activePublicKey);
            LOG.warn("Ephemeral demo RSA-2048 JWT keypair initialized with thumbprint-bound kid={}", this.activeKid);
        }

        if (previousPublicKeysSpec != null && !previousPublicKeysSpec.isBlank()) {
            for (String segment : previousPublicKeysSpec.split(";")) {
                String trimmed = segment.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                int eqIdx = trimmed.indexOf('=');
                if (eqIdx <= 0 || eqIdx == trimmed.length() - 1) {
                    throw new IllegalStateException(
                            "Invalid app.jwt.previous-public-keys entry (expected kid=pemOrBase64): " + trimmed);
                }
                String oldKid = trimmed.substring(0, eqIdx).trim();
                String oldPem = trimmed.substring(eqIdx + 1).trim();
                if (keyMap.containsKey(oldKid)) {
                    throw new IllegalStateException("Duplicate JWT verification kid configured: " + oldKid);
                }
                keyMap.put(oldKid, parseX509PublicKey(oldPem));
            }
        }
        this.verificationKeysByKid = Collections.unmodifiableMap(keyMap);
    }

    /**
     * 为目标系统会话签发携带当前活跃 {@code kid} 头部的 RS256 最小化访问令牌。
     *
     * <p>职责：绑定不可变 {@code subject}、独立 {@code sessionId}、目标系统 {@code aud} 与 {@code tokenVersion}。
     * <p>GRASP：信息专家（Information Expert）。使用当前活跃私钥签发令牌并在头部写入对应 {@code kid} 供下游与本中心按标识定位公钥。
     *
     * @param subject            永久主体标识
     * @param sessionId          会话主键 ID
     * @param audienceSystemCode 受众业务系统唯一编码
     * @param tokenVersion       当前用户令牌世代号
     * @return 签发的访问令牌信息
     */
    @Override
    public IssuedAccessToken issueToken(
            String subject, long sessionId, String audienceSystemCode, long tokenVersion) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(ttlSeconds);
        String jti = UUID.randomUUID().toString();
        String jwt = Jwts.builder()
                .header().keyId(activeKid).and()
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
     * 按 JWT Header {@code kid} 定位活跃或历史轮换公钥，验证 RS256 签名、发行者与有效期并提取会话声明。
     *
     * <p>职责：明确区分令牌过期（{@code TOKEN_EXPIRED}）与签名/密钥标识无效（{@code TOKEN_SIGNATURE_INVALID}）。
     * <p>GRASP：信息专家（Information Expert）。直接依据内部维护的 {@code kid -> RSAPublicKey} 映射支持平滑密钥轮换。
     *
     * @param rawJwt 不含 {@code Bearer } 前缀的原始 JWT 串
     * @return 已验签的令牌声明
     */
    @Override
    public VerifiedJwtClaims parseAndVerify(String rawJwt) {
        if (rawJwt == null || rawJwt.isBlank()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "缺少 Bearer 访问令牌");
        }
        try {
            Claims claims = Jwts.parser()
                    .keyLocator(this::locateVerificationKey)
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
        } catch (BusinessException bex) {
            throw bex;
        } catch (ExpiredJwtException ex) {
            throw new BusinessException(BusinessErrorCode.TOKEN_EXPIRED, "访问令牌已过期，请重新登录");
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.TOKEN_SIGNATURE_INVALID, "访问令牌签名无效");
        }
    }

    /**
     * 按 RFC 7517 标准输出包含当前活跃公钥及全部过渡期轮换历史公钥的 JWKS 结构。
     *
     * <p>职责：严格剥离私钥参数，仅供外部系统无状态离线验签与平滑轮换缓存刷新。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 标准 JWKS 公钥列表映射
     */
    @Override
    public Map<String, Object> publicJwks() {
        List<Map<String, Object>> keys = new ArrayList<>(verificationKeysByKid.size());
        for (Map.Entry<String, RSAPublicKey> entry : verificationKeysByKid.entrySet()) {
            RSAPublicKey pub = entry.getValue();
            Map<String, Object> jwk = new LinkedHashMap<>();
            jwk.put("kty", "RSA");
            jwk.put("use", "sig");
            jwk.put("alg", "RS256");
            jwk.put("kid", entry.getKey());
            jwk.put("n", base64UrlUnsigned(pub.getModulus()));
            jwk.put("e", base64UrlUnsigned(pub.getPublicExponent()));
            keys.add(Collections.unmodifiableMap(jwk));
        }
        return Map.of("keys", List.copyOf(keys));
    }

    /**
     * 返回当前用于新令牌签名的活跃密钥标识 {@code kid}（供自检与轮换测试核对）。
     *
     * @return 当前活跃签名密钥 {@code kid}
     */
    public String activeKid() {
        return activeKid;
    }

    /**
     * 根据 JWT Header 中的 {@code kid} 查找匹配的 RSA 验签公钥，未知或缺失 {@code kid} 时拒绝验签。
     *
     * @param header JJWT 解析出的令牌头部
     * @return 匹配的 RSA 公钥
     */
    private Key locateVerificationKey(Header header) {
        String headerKid = (header instanceof JwsHeader jwsHeader)
                ? jwsHeader.getKeyId()
                : (header.get("kid") == null ? null : header.get("kid").toString());
        if (headerKid == null || headerKid.isBlank()) {
            if (verificationKeysByKid.size() == 1) {
                return activePublicKey;
            }
            throw new BusinessException(BusinessErrorCode.TOKEN_SIGNATURE_INVALID, "多密钥轮换模式下访问令牌缺少 kid 头部");
        }
        RSAPublicKey matched = verificationKeysByKid.get(headerKid.trim());
        if (matched == null) {
            throw new BusinessException(BusinessErrorCode.TOKEN_SIGNATURE_INVALID, "未知或已淘汰的令牌密钥标识: " + headerKid);
        }
        return matched;
    }

    /**
     * 生成 2048-bit RSA 密钥对（仅供显式允许的本地演示模式或契约单测使用）。
     *
     * @return 新生成的 RSA-2048 密钥对
     */
    private static KeyPair generateRsa2048KeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("RSA-2048 unavailable", ex);
        }
    }

    /**
     * 计算 RSA 公钥 DER 编码的 SHA-256 前 4 字节（8 位十六进制）指纹，用于区分不同实例或不同启动周期的临时密钥 {@code kid}。
     *
     * @param publicKey RSA 公钥
     * @return 8 位小写十六进制公钥指纹
     */
    private static String publicKeyThumbprintHex(RSAPublicKey publicKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded());
            return HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * 解析 PKCS#8 格式 PEM 或纯 Base64 文本为 {@link RSAPrivateKey}。
     *
     * @param pemOrBase64 PKCS#8 PEM 或 Base64 编码字符串
     * @return 解析后的 RSA 私钥
     */
    private static RSAPrivateKey parsePkcs8PrivateKey(String pemOrBase64) {
        byte[] der = decodePemOrBase64(pemOrBase64, "PRIVATE KEY");
        try {
            return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException | ClassCastException ex) {
            throw new IllegalStateException("Invalid PKCS#8 RSA private key in app.jwt.private-key-pem", ex);
        }
    }

    /**
     * 解析 X.509 格式 PEM 或纯 Base64 文本为 {@link RSAPublicKey}。
     *
     * @param pemOrBase64 X.509 PEM 或 Base64 编码字符串
     * @return 解析后的 RSA 公钥
     */
    private static RSAPublicKey parseX509PublicKey(String pemOrBase64) {
        byte[] der = decodePemOrBase64(pemOrBase64, "PUBLIC KEY");
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException | ClassCastException ex) {
            throw new IllegalStateException("Invalid X.509 RSA public key in JWT configuration", ex);
        }
    }

    /**
     * 剥离可选的 PEM 头尾封装与空白字符并执行 Base64 解码。
     *
     * @param pemOrBase64 原始 PEM 或 Base64 字符串
     * @param label       PEM 标签名（如 {@code PRIVATE KEY} / {@code PUBLIC KEY}）
     * @return DER 字节数组
     */
    private static byte[] decodePemOrBase64(String pemOrBase64, String label) {
        String cleaned = pemOrBase64
                .replace("-----BEGIN " + label + "-----", "")
                .replace("-----END " + label + "-----", "")
                .replace("\\n", "")
                .replaceAll("\\s+", "");
        try {
            return Base64.getDecoder().decode(cleaned);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Malformed Base64 in RSA " + label, ex);
        }
    }

    /**
     * 将 RSA 模数或指数转换为符合 RFC 7518 规范的无符号无填充 Base64URL 字符串（去掉正数大整数首字节符号零位）。
     *
     * @param value RSA 正整数参数
     * @return 无符号 Base64URL 字符串
     */
    private static String base64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
