package com.xmu.rbac3.service.port.security;

import java.time.Instant;
import java.util.Map;

/**
 * 密码学（BCrypt / AES-256-GCM / 三表 HMAC-SHA256）与 RS256 JWT 统一基础设施端口集合。
 */
public final class CryptoAndTokenPorts {

    /**
     * 私有构造器，禁止实例化端口命名空间容器类。
     */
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
     * 口令单向加密与校验端口（BCrypt + UTF-8 {@code <= 72} 字节防截断守卫）。
     */
    public interface PasswordCryptoPort {

        /**
         * 校验新密码不超过 72 字节并使用 BCrypt 生成带随机盐的单向哈希摘要。
         *
         * @param rawPassword 新密码明文
         * @return BCrypt 哈希字符串
         */
        String hashNewPassword(String rawPassword);

        /**
         * 验证登录提交的明文密码是否与存储的 BCrypt 哈希匹配（超过 72 字节直接拒绝防截断碰撞）。
         *
         * @param rawPassword 登录提交的明文密码
         * @param bcryptHash  存储的 BCrypt 哈希摘要
         * @return 匹配返回 {@code true}
         */
        boolean matchesLoginPassword(String rawPassword, String bcryptHash);
    }

    /**
     * 用户敏感资料（姓名、电话号码、学工号）对称加解密端口（AES-256-GCM + 独立密钥盲索引）。
     */
    public interface FieldEncryptionPort {

        /**
         * 返回当前写入新敏感密文时使用的活跃密钥版本号。
         *
         * @return 活跃 PII 密钥版本标识
         */
        String currentKeyVersion();

        /**
         * 使用绑定用户 {@code subject} 与列名的 AAD 执行 AES-256-GCM 加密，并计算精确查询盲索引。
         *
         * @param subject    用户永久主体标识
         * @param columnName 敏感列逻辑名
         * @param plaintext  敏感字段明文
         * @return 密文、Nonce、盲索引与版本载体
         */
        EncryptedField encryptUserPii(String subject, String columnName, String plaintext);

        /**
         * 校验 GCM 标签与列绑定 AAD 后解密用户敏感字段，篡改时以 {@code 503 DATA_INTEGRITY_UNAVAILABLE} 阻断。
         *
         * @param subject          用户永久主体标识
         * @param columnName       敏感列逻辑名
         * @param ciphertextBase64 Base64 密文
         * @param nonceBase64      Base64 随机 Nonce
         * @param keyVersion       记录加密密钥版本
         * @return 解密后的明文
         */
        String decryptUserPii(String subject, String columnName, String ciphertextBase64, String nonceBase64, String keyVersion);

        /**
         * 以审计请求 {@code requestId} 作为 AAD 加密审计记录中的操作者姓名快照（不生成盲索引）。
         *
         * @param requestId 审计请求唯一标识
         * @param actorName 操作者姓名明文
         * @return 不含盲索引的加密结果
         */
        EncryptedField encryptAuditActorName(String requestId, String actorName);

        /**
         * 校验审计请求 {@code requestId} AAD 并解密历史操作者姓名快照。
         *
         * @param requestId        审计请求唯一标识
         * @param ciphertextBase64 Base64 密文
         * @param nonceBase64      Base64 Nonce
         * @param keyVersion       记录加密密钥版本
         * @return 解密后的操作者姓名
         */
        String decryptAuditActorName(String requestId, String ciphertextBase64, String nonceBase64, String keyVersion);

        /**
         * 对去空白并转小写的原始查询词计算独立密钥 HMAC-SHA256 精确检索盲索引。
         *
         * @param rawValue 原始明文或检索词
         * @return 十六进制盲索引摘要
         */
        String computeBlindIndex(String rawValue);

        /**
         * 对展示用手机号明文执行中间四位掩码脱敏。
         *
         * @param decryptedPhone 已解密手机号
         * @return 脱敏后的手机号字符串
         */
        String maskPhone(String decryptedPhone);
    }

    /**
     * 三张核心表（{@code sys_user}、{@code sys_user_role}、{@code sys_role_ui_resource}）HMAC-SHA256 防篡改签名与验签端口。
     */
    public interface RowIntegrityMacPort {

        /**
         * 返回当前写入新行完整性签名时使用的活跃 MAC 密钥版本号。
         *
         * @return 活跃 MAC 密钥版本标识
         */
        String currentMacKeyVersion();

        /**
         * 对 {@code sys_user} 行的全部受保护字段生成规范化 HMAC-SHA256 十六进制签名。
         *
         * @return 64 位小写十六进制行签名
         */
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

        /**
         * 常数时间核验 {@code sys_user} 行 HMAC 签名；失配时写入高危安全告警并抛出 {@code 503 DATA_INTEGRITY_UNAVAILABLE}。
         */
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

        /**
         * 对 {@code sys_user_role} 用户直接角色指派关系行计算 HMAC-SHA256 签名。
         *
         * @return 64 位小写十六进制关系签名
         */
        String signUserRoleRelation(long userId, long roleId, Long assignedBy, Instant assignedAt, String macKeyVersion);

        /**
         * 常数时间核验 {@code sys_user_role} 关系行 HMAC 签名，失配时立即 503 Fail-closed。
         */
        void verifyUserRoleOrFailClosed(
                long userId,
                long roleId,
                Long assignedBy,
                Instant assignedAt,
                String storedMac,
                String macKeyVersion
        );

        /**
         * 对 {@code sys_role_ui_resource} 角色直接 UI 授权关系行计算 HMAC-SHA256 签名。
         *
         * @return 64 位小写十六进制关系签名
         */
        String signRoleUiGrantRelation(long systemId, long roleId, long uiResourceId, Instant grantedAt, String macKeyVersion);

        /**
         * 常数时间核验 {@code sys_role_ui_resource} 关系行 HMAC 签名，失配时立即 503 Fail-closed。
         */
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

        /**
         * 签发绑定唯一受众系统、会话 ID 与当前 {@code tokenVersion} 的最小化 RS256 JWT 访问令牌。
         *
         * @param subject            永久主体标识
         * @param sessionId          会话主键 ID
         * @param audienceSystemCode 受众业务系统唯一编码
         * @param tokenVersion       当前用户令牌世代号
         * @return 签发的访问令牌信息
         */
        IssuedAccessToken issueToken(String subject, long sessionId, String audienceSystemCode, long tokenVersion);

        /**
         * 验证 RS256 签名、发行者与有效期并提取已验证的会话令牌声明。
         *
         * @param rawJwt 不含 {@code Bearer } 前缀的原始 JWT 串
         * @return 已验签的令牌声明
         */
        VerifiedJwtClaims parseAndVerify(String rawJwt);

        /**
         * 返回标准 RFC 7517 JWKS 公钥集合映射供接入业务系统本地验签。
         *
         * @return JWKS JSON 映射
         */
        Map<String, Object> publicJwks();
    }
}
