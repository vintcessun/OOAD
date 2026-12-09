package com.xmu.rbac3.service.port.security;

import java.time.Instant;
import java.util.Map;

/**
 * 密码学（BCrypt / AES-256-GCM / 三表 HMAC-SHA256）与 RS256 JWT 统一基础设施端口集合。
 */
public final class CryptoAndTokenPorts {

    private CryptoAndTokenPorts() {
    }

    /** AES-256-GCM 密文、随机 nonce、盲索引 HMAC 与密钥版本载体。 */
    public record EncryptedField(String ciphertextBase64, String nonceBase64, String blindIndexHmac, String keyVersion) {
    }

    /** 最小化 RS256 会话 JWT 声明（不含 roles 与 permissions）。 */
    public record VerifiedJwtClaims(
            String subject,
            long sessionId,
            String audienceSystemCode,
            long tokenVersion,
            String jti,
            Instant issuedAt,
            Instant expiresAt
    ) {
    }

    /** 已签发的会话访问令牌。 */
    public record IssuedAccessToken(String accessToken, long expiresInSeconds, String jti, Instant expiresAt) {
    }

    /**
     * 口令单向加密与校验端口（成绩办法 V8 第 2 条：BCrypt + UTF-8 <= 72 字节防截断守卫）。
     */
    public interface PasswordCryptoPort {
        String hashNewPassword(String rawPassword);
        boolean matchesLoginPassword(String rawPassword, String bcryptHash);
    }

    /**
     * 用户敏感资料（姓名、电话号码、学工号）对称加解密端口（成绩办法 V8 第 2 条：AES-256-GCM + 盲索引）。
     */
    public interface FieldEncryptionPort {
        String currentKeyVersion();
        EncryptedField encryptUserPii(String subject, String columnName, String plaintext);
        String decryptUserPii(String subject, String columnName, String ciphertextBase64, String nonceBase64, String keyVersion);
        EncryptedField encryptAuditActorName(String requestId, String actorName);
        String decryptAuditActorName(String requestId, String ciphertextBase64, String nonceBase64, String keyVersion);
        String computeBlindIndex(String rawValue);
        String maskPhone(String decryptedPhone);
    }

    /**
     * 三张核心表（{@code sys_user}、{@code sys_user_role}、{@code sys_role_ui_resource}）HMAC-SHA256 防篡改签名与验签端口。
     */
    public interface RowIntegrityMacPort {
        String currentMacKeyVersion();

        String signUserRow(
                String subject,
                String username,
                String passwordHash,
                String nameCiphertext,
                String nameNonce,
                String noCiphertext,
                String noNonce,
                String phoneCiphertext,
                String phoneNonce,
                String piiKeyVersion,
                long departmentId,
                String status,
                long tokenVersion,
                long userRoleVersion,
                boolean mustChangePassword,
                int failedLoginCount,
                Instant lockedUntil,
                Instant createdAt,
                String macKeyVersion
        );

        void verifyUserRowOrFailClosed(
                Long userId,
                String subject,
                String username,
                String passwordHash,
                String nameCiphertext,
                String nameNonce,
                String noCiphertext,
                String noNonce,
                String phoneCiphertext,
                String phoneNonce,
                String piiKeyVersion,
                long departmentId,
                String status,
                long tokenVersion,
                long userRoleVersion,
                boolean mustChangePassword,
                int failedLoginCount,
                Instant lockedUntil,
                Instant createdAt,
                String storedMac,
                String macKeyVersion
        );

        String signUserRoleRelation(long userId, long roleId, Long assignedBy, Instant assignedAt, String macKeyVersion);

        void verifyUserRoleOrFailClosed(
                long userId,
                long roleId,
                Long assignedBy,
                Instant assignedAt,
                String storedMac,
                String macKeyVersion
        );

        String signRoleUiGrantRelation(long systemId, long roleId, long uiResourceId, Instant grantedAt, String macKeyVersion);

        void verifyRoleUiGrantOrFailClosed(
                long systemId,
                long roleId,
                long uiResourceId,
                Instant grantedAt,
                String storedMac,
                String macKeyVersion
        );
    }

    /**
     * RS256 会话访问令牌与 JWKS 公钥集端口。
     */
    public interface JwtTokenPort {
        IssuedAccessToken issueToken(String subject, long sessionId, String audienceSystemCode, long tokenVersion);
        VerifiedJwtClaims parseAndVerify(String rawJwt);
        Map<String, Object> publicJwks();
    }
}
