package com.xmu.rbac3.infrastructure.crypto;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.EncryptedField;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 用户姓名、电话号码与学工号 AES-256-GCM 认证加解密及独立密钥盲索引适配器。
 *
 * <p>设计整改说明（消除审查项 C03）：移除原私有辅助方法 {@code encryptWithAad(..., boolean withBlindIndex)} 中的布尔控制开关，
 * 让底层加密辅助方法专职执行 AES-256-GCM 认证加密，需要盲索引的调用方显式调用 {@link #computeBlindIndex(String)} 组装结果。
 */
@Component
public class AesGcmFieldEncryptionAdapter implements FieldEncryptionPort {

    private static final String AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;

    private final String keyVersion;
    private final SecretKey aesKey;
    private final SecretKey blindIndexKey;
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * 承载单次 AES-256-GCM 认证加密产出的密文与随机初始化向量（不含盲索引）。
     */
    private record AesGcmCipherPayload(
            String ciphertextBase64,
            String nonceBase64
    ) {
    }

    /**
     * 加载彼此物理隔离的 AES-256 数据加密密钥与 HMAC-SHA256 盲索引搜索密钥。
     *
     * <p>职责：解码并校验 32 字节 AES-256 主密钥与独立盲索引 HMAC 密钥，绑定当前活跃密钥版本号。
     * <p>GRASP：保护变化（Protected Variations）。将密钥材料、版本标识与底层 JCE 算法参数隔离在单一密码学适配器中。
     *
     * @param keyVersion     当前活跃 PII 加密密钥版本标识
     * @param aesKeyBase64   Base64 编码的 32 字节 AES-256 密钥
     * @param blindKeyBase64 Base64 编码的独立盲索引 HMAC-SHA256 密钥
     */
    public AesGcmFieldEncryptionAdapter(
            @Value("${app.crypto.pii-key-version:aes-v1}") String keyVersion,
            @Value("${app.crypto.aes-key-base64}") String aesKeyBase64,
            @Value("${app.crypto.blind-index-key-base64}") String blindKeyBase64) {
        this.keyVersion = keyVersion;
        byte[] aesBytes = Base64.getDecoder().decode(aesKeyBase64);
        if (aesBytes.length != 32) {
            throw new IllegalStateException("AES-256 key must be 32 bytes, got " + aesBytes.length);
        }
        this.aesKey = new SecretKeySpec(aesBytes, "AES");
        byte[] blindBytes = Base64.getDecoder().decode(blindKeyBase64);
        this.blindIndexKey = new SecretKeySpec(blindBytes, "HmacSHA256");
    }

    /**
     * 返回当前适配器写入新密文时使用的 PII 密钥版本标识。
     *
     * <p>职责：向持久化层提供与当前密文匹配的 {@code pii_key_version} 列值。
     *
     * @return 当前活跃 PII 密钥版本字符串
     */
    @Override
    public String currentKeyVersion() {
        return keyVersion;
    }

    /**
     * 对用户敏感字段执行带 AAD 绑定的 AES-256-GCM 认证加密，并显式计算精确查询盲索引后封装返回。
     *
     * <p>职责：将 AAD 绑定为 {@code sys_user|subject|columnName|keyVersion}，阻止跨用户或跨列交换密文的替换篡改，并附带独立密钥盲索引。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。显式组合纯加密步骤与盲索引计算步骤，不使用布尔控制标志。
     *
     * @param subject    永久不可变用户主体标识
     * @param columnName 目标敏感列逻辑名（如 {@code name} / {@code no} / {@code phone}）
     * @param plaintext  待加密的原始明文
     * @return 包含密文、Nonce、盲索引与密钥版本的不可变对象；空白输入返回 {@code null}
     */
    @Override
    public EncryptedField encryptUserPii(String subject, String columnName, String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return null;
        }
        String aad = "sys_user|" + subject + "|" + columnName + "|" + keyVersion;
        AesGcmCipherPayload cipherPayload = encryptAesGcmWithAad(aad, plaintext);
        String blindIndex = computeBlindIndex(plaintext);
        return new EncryptedField(
                cipherPayload.ciphertextBase64(),
                cipherPayload.nonceBase64(),
                blindIndex,
                keyVersion);
    }

    /**
     * 验证 GCM 认证标签与列绑定 AAD 后解密用户敏感字段。
     *
     * <p>职责：检测密文或 AAD 关联列是否被篡改，一旦认证失败立即以 {@code 503 DATA_INTEGRITY_UNAVAILABLE} 拒绝服务。
     * <p>GRASP：信息专家（Information Expert）。使用与加密时严格对称的 AAD 规则还原敏感明文。
     *
     * @param subject          用户永久主体标识
     * @param columnName       敏感列逻辑名
     * @param ciphertextBase64 Base64 密文
     * @param nonceBase64      Base64 12 字节随机 Nonce
     * @param version          记录保存时的密钥版本
     * @return 解密后的明文；空列值返回 {@code null}
     */
    @Override
    public String decryptUserPii(
            String subject, String columnName, String ciphertextBase64, String nonceBase64, String version) {
        if (ciphertextBase64 == null || nonceBase64 == null) {
            return null;
        }
        String aad = "sys_user|" + subject + "|" + columnName + "|" + version;
        return decryptWithAad(aad, ciphertextBase64, nonceBase64);
    }

    /**
     * 加密审计日志中的操作者姓名快照（审计表无需按加密姓名建盲索引，盲索引字段固定置空）。
     *
     * <p>职责：以审计记录 {@code requestId} 作为 AAD 锚点保护历史操作者姓名快照不落明文。
     * <p>GRASP：纯虚构（Pure Fabrication）。直接调用纯 AES-GCM 加密辅助方法并组装无盲索引结果，职责清晰无控制开关。
     *
     * @param requestId 审计请求唯一标识
     * @param actorName 操作者姓名明文
     * @return 不含盲索引的加密结果；空白姓名返回 {@code null}
     */
    @Override
    public EncryptedField encryptAuditActorName(String requestId, String actorName) {
        if (actorName == null || actorName.isBlank()) {
            return null;
        }
        String aad = "sys_audit_log|" + requestId + "|actor_name|" + keyVersion;
        AesGcmCipherPayload cipherPayload = encryptAesGcmWithAad(aad, actorName);
        return new EncryptedField(
                cipherPayload.ciphertextBase64(),
                cipherPayload.nonceBase64(),
                null,
                keyVersion);
    }

    /**
     * 解密审计日志中的操作者姓名快照。
     *
     * <p>职责：与 {@link #encryptAuditActorName} 对称校验 {@code requestId} AAD 并还原历史操作者姓名。
     * <p>GRASP：纯虚构（Pure Fabrication）。集中维护审计表关联认证数据格式。
     *
     * @param requestId        审计请求唯一标识
     * @param ciphertextBase64 Base64 密文
     * @param nonceBase64      Base64 Nonce
     * @param version          记录加密密钥版本
     * @return 解密后的操作者姓名；空列值返回 {@code null}
     */
    @Override
    public String decryptAuditActorName(
            String requestId, String ciphertextBase64, String nonceBase64, String version) {
        if (ciphertextBase64 == null || nonceBase64 == null) {
            return null;
        }
        return decryptWithAad("sys_audit_log|" + requestId + "|actor_name|" + version, ciphertextBase64, nonceBase64);
    }

    /**
     * 对规范化（去首尾空白并转小写）后的查询词计算独立密钥 HMAC-SHA256 盲索引。
     *
     * <p>职责：支持在不解密全表的前提下对加密姓名、手机号、学工号做精确等值检索。
     * <p>GRASP：信息专家（Information Expert）。掌握规范化规则与独立盲索引密钥，确保写入与查询两侧计算结果一致。
     *
     * @param rawValue 原始明文或查询词
     * @return 64 位小写十六进制盲索引摘要；空白输入返回 {@code null}
     */
    @Override
    public String computeBlindIndex(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            return null;
        }
        String normalized = rawValue.trim().toLowerCase(Locale.ROOT);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(blindIndexKey);
            byte[] digest = mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "盲索引计算失败");
        }
    }

    /**
     * 对常规管理列表展示的解密电话号码执行最小信息披露脱敏（保留前 3 位与后 4 位）。
     *
     * <p>职责：统一手机号展示脱敏规则（如 {@code 138****5678}），防止多处手写产生格式偏差。
     * <p>GRASP：信息专家（Information Expert）。将敏感字段展示掩码规则内聚在字段安全适配器中。
     *
     * @param decryptedPhone 已解密的电话号码明文
     * @return 脱敏后的掩码字符串；空白输入返回 {@code null}
     */
    @Override
    public String maskPhone(String decryptedPhone) {
        if (decryptedPhone == null || decryptedPhone.isBlank()) {
            return null;
        }
        String trimmed = decryptedPhone.trim();
        if (trimmed.length() >= 7) {
            return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 4);
        }
        return "****";
    }

    /**
     * 专职执行带关联认证数据（AAD）的 AES-256-GCM 认证加密，每次生成全新 12 字节密码学安全随机 Nonce。
     *
     * <p>职责：仅负责对称认证加密并返回密文与 Nonce，不附带盲索引分支判断（消除 C03 控制耦合）。
     *
     * @param aad       关联认证数据字符串
     * @param plaintext 待加密明文
     * @return 包含 Base64 密文与 Base64 Nonce 的纯加密载荷
     */
    private AesGcmCipherPayload encryptAesGcmWithAad(String aad, String plaintext) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            secureRandom.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new AesGcmCipherPayload(
                    Base64.getEncoder().encodeToString(encrypted),
                    Base64.getEncoder().encodeToString(nonce));
        } catch (GeneralSecurityException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "敏感字段加密失败");
        }
    }

    /**
     * 使用给定的关联认证数据（AAD）与 12 字节 Nonce 解密并验证 AES-256-GCM 密文。
     *
     * <p>职责：统一执行底层 JCE GCM 解密并在认证标签校验失败时转换为 {@code 503 DATA_INTEGRITY_UNAVAILABLE}。
     *
     * @param aad              关联认证数据字符串
     * @param ciphertextBase64 Base64 密文
     * @param nonceBase64      Base64 Nonce
     * @return 解密后的 UTF-8 明文字符串
     */
    private String decryptWithAad(String aad, String ciphertextBase64, String nonceBase64) {
        try {
            byte[] nonce = Base64.getDecoder().decode(nonceBase64);
            byte[] ciphertext = Base64.getDecoder().decode(ciphertextBase64);
            Cipher cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "敏感字段密文认证失败，疑似数据篡改");
        }
    }
}
