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
 * 用户姓名、电话号码与学工号 AES-256-GCM 认证加解密及独立密钥盲索引适配器（成绩办法 V8 第 2 条）。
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
     * 责任：加载彼此物理隔离的 AES-256 数据加密密钥与 HMAC-SHA256 盲索引搜索密钥。
     *
     * <p>GRASP：保护变化（Protected Variations）。将密钥材料、版本标识与底层 JCE 算法参数隔离在单一密码学适配器中。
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

    @Override
    public String currentKeyVersion() {
        return keyVersion;
    }

    /**
     * 责任：对用户敏感字段执行带 AAD 绑定的 AES-256-GCM 加密，并同步生成精确查询盲索引。
     *
     * <p>GRASP：信息专家（Information Expert）。AAD 绑定 {@code sys_user|subject|columnName|keyVersion}，
     * 从密码学上阻止跨用户或跨列交换密文的替换篡改。
     */
    @Override
    public EncryptedField encryptUserPii(String subject, String columnName, String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return null;
        }
        String aad = "sys_user|" + subject + "|" + columnName + "|" + keyVersion;
        return encryptWithAad(aad, plaintext, true);
    }

    /**
     * 责任：验证 GCM Tag 与 AAD 后解密用户敏感字段。
     *
     * <p>GRASP：信息专家（Information Expert）。GCM 认证标签校验失败意味着密文或 AAD 关联列被篡改，立即以 503 Fail-closed 拒绝。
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
     * 责任：加密审计日志中的操作者姓名快照。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。用审计 {@code requestId} 作为 AAD 锚点保护历史姓名快照不落明文。
     */
    @Override
    public EncryptedField encryptAuditActorName(String requestId, String actorName) {
        if (actorName == null || actorName.isBlank()) {
            return null;
        }
        return encryptWithAad("sys_audit_log|" + requestId + "|actor_name|" + keyVersion, actorName, false);
    }

    /**
     * 责任：解密审计日志中的操作者姓名快照。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。与 {@link #encryptAuditActorName} 对称校验 AAD 并还原历史操作者姓名。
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
     * 责任：对规范化（去首尾空白并转小写）后的查询词计算独立密钥 HMAC-SHA256 盲索引。
     *
     * <p>GRASP：信息专家（Information Expert）。支持在不解密全表的情况下对加密姓名、手机号、学工号做精确索引查询。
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
     * 责任：对常规管理列表展示的解密电话号码执行最小信息披露脱敏。
     *
     * <p>GRASP：信息专家（Information Expert）。统一脱敏规则（如 {@code 138****5678}），防止多处手写产生格式偏差。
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

    private EncryptedField encryptWithAad(String aad, String plaintext, boolean withBlindIndex) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            secureRandom.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new EncryptedField(
                    Base64.getEncoder().encodeToString(encrypted),
                    Base64.getEncoder().encodeToString(nonce),
                    withBlindIndex ? computeBlindIndex(plaintext) : null,
                    keyVersion);
        } catch (GeneralSecurityException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "敏感字段加密失败");
        }
    }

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
