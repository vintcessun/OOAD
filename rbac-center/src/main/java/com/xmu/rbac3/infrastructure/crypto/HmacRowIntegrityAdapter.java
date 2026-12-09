package com.xmu.rbac3.infrastructure.crypto;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SecurityLogEntry;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.RowIntegrityMacPort;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 三张核心授权与身份表（{@code sys_user}、{@code sys_user_role}、{@code sys_role_ui_resource}）
 * HMAC-SHA256 完整性签名与常量时间验签适配器（成绩办法 V8 第 2 条）。
 */
@Component
public class HmacRowIntegrityAdapter implements RowIntegrityMacPort {

    private final String macKeyVersion;
    private final SecretKey macKey;
    private final OperationalLogPort operationalLogPort;
    private final Environment environment;

    /**
     * 责任：加载专用行完整性 HMAC 密钥并注入 MongoDB 安全告警日志端口。
     *
     * <p>GRASP：保护变化（Protected Variations）与低耦合（Low Coupling）。把规范化签名串格式与安全告警联动封入基础设施适配器。
     */
    public HmacRowIntegrityAdapter(
            @Value("${app.crypto.mac-key-version:hmac-v1}") String macKeyVersion,
            @Value("${app.crypto.row-hmac-key-base64}") String hmacKeyBase64,
            OperationalLogPort operationalLogPort,
            Environment environment) {
        this.macKeyVersion = macKeyVersion;
        this.macKey = new SecretKeySpec(Base64.getDecoder().decode(hmacKeyBase64), "HmacSHA256");
        this.operationalLogPort = operationalLogPort;
        this.environment = environment;
    }

    /**
     * 返回当前写入新行完整性签名时使用的活跃 MAC 密钥版本标识。
     *
     * @return 当前活跃 MAC 密钥版本字符串
     */
    @Override
    public String currentMacKeyVersion() {
        return macKeyVersion;
    }

    /**
     * 责任：对 {@code sys_user} 受保护字段生成规范化 HMAC-SHA256 签名。
     *
     * <p>GRASP：信息专家（Information Expert）。覆盖用户身份、口令摘要、全部密文与 nonce、部门、状态、tokenVersion、锁定状态等关键列。
     */
    @Override
    public String signUserRow(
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
            String keyVer) {
        String canonical = String.join(
                "|",
                "v1:sys_user",
                nullSafe(subject),
                nullSafe(username),
                nullSafe(passwordHash),
                nullSafe(nameCiphertext),
                nullSafe(nameNonce),
                nullSafe(noCiphertext),
                nullSafe(noNonce),
                nullSafe(phoneCiphertext),
                nullSafe(phoneNonce),
                nullSafe(piiKeyVersion),
                Long.toString(departmentId),
                nullSafe(status),
                Long.toString(tokenVersion),
                Long.toString(userRoleVersion),
                Boolean.toString(mustChangePassword),
                Integer.toString(failedLoginCount),
                epochMs(lockedUntil),
                epochMs(createdAt),
                nullSafe(keyVer));
        return hmacHex(canonical);
    }

    /**
     * 责任：常量时间核验 {@code sys_user} 行 HMAC；一旦发现篡改立即写入 MongoDB 安全日志并抛 503 Fail-closed。
     *
     * <p>GRASP：信息专家（Information Expert）。阻断直接改数据库提升用户状态或替换口令哈希的旁路攻击。
     */
    @Override
    public void verifyUserRowOrFailClosed(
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
            String keyVer) {
        String expected = signUserRow(
                subject,
                username,
                passwordHash,
                nameCiphertext,
                nameNonce,
                noCiphertext,
                noNonce,
                phoneCiphertext,
                phoneNonce,
                piiKeyVersion,
                departmentId,
                status,
                tokenVersion,
                userRoleVersion,
                mustChangePassword,
                failedLoginCount,
                lockedUntil,
                createdAt,
                keyVer);
        assertConstantTimeEqualsOrFailClosed("sys_user", "id=" + userId + ",subject=" + subject, expected, storedMac);
    }

    /**
     * 责任：对 {@code sys_user_role} 用户—角色直接指派关系生成 HMAC-SHA256 签名。
     *
     * <p>GRASP：信息专家（Information Expert）。绑定 userId、roleId、指派人与指派毫秒时间戳，防数据库私插超管关联。
     */
    @Override
    public String signUserRoleRelation(
            long userId, long roleId, Long assignedBy, Instant assignedAt, String keyVer) {
        String canonical = String.join(
                "|",
                "v1:sys_user_role",
                Long.toString(userId),
                Long.toString(roleId),
                assignedBy == null ? "<null>" : Long.toString(assignedBy),
                epochMs(assignedAt),
                nullSafe(keyVer));
        return hmacHex(canonical);
    }

    /**
     * 责任：核验 {@code sys_user_role} 关系签名，失配时触发 MongoDB 告警并抛 503 Fail-closed。
     */
    @Override
    public void verifyUserRoleOrFailClosed(
            long userId, long roleId, Long assignedBy, Instant assignedAt, String storedMac, String keyVer) {
        String expected = signUserRoleRelation(userId, roleId, assignedBy, assignedAt, keyVer);
        assertConstantTimeEqualsOrFailClosed(
                "sys_user_role", "user_id=" + userId + ",role_id=" + roleId, expected, storedMac);
    }

    /**
     * 责任：对 {@code sys_role_ui_resource} 角色—权限关系生成 HMAC-SHA256 签名。
     *
     * <p>GRASP：信息专家（Information Expert）。绑定 systemId、roleId、uiResourceId 与授权时间戳，防私改角色权限。
     */
    @Override
    public String signRoleUiGrantRelation(
            long systemId, long roleId, long uiResourceId, Instant grantedAt, String keyVer) {
        String canonical = String.join(
                "|",
                "v1:sys_role_ui_resource",
                Long.toString(systemId),
                Long.toString(roleId),
                Long.toString(uiResourceId),
                epochMs(grantedAt),
                nullSafe(keyVer));
        return hmacHex(canonical);
    }

    /**
     * 责任：核验 {@code sys_role_ui_resource} 关系签名，失配时触发 MongoDB 告警并抛 503 Fail-closed。
     */
    @Override
    public void verifyRoleUiGrantOrFailClosed(
            long systemId, long roleId, long uiResourceId, Instant grantedAt, String storedMac, String keyVer) {
        String expected = signRoleUiGrantRelation(systemId, roleId, uiResourceId, grantedAt, keyVer);
        assertConstantTimeEqualsOrFailClosed(
                "sys_role_ui_resource",
                "system_id=" + systemId + ",role_id=" + roleId + ",ui_resource_id=" + uiResourceId,
                expected,
                storedMac);
    }

    /**
     * 以常数时间比较期望 HMAC 与数据库存储 HMAC；若失配立即写入 MongoDB 最高级别安全告警并抛出 {@code 503 DATA_INTEGRITY_UNAVAILABLE}。
     *
     * @param table       发生验签的核心表名
     * @param targetKey   记录主键摘要
     * @param expectedHex 重新计算出的期望 HMAC 十六进制字符串
     * @param storedHex   数据库中存储的 HMAC 十六进制字符串
     */
    private void assertConstantTimeEqualsOrFailClosed(
            String table, String targetKey, String expectedHex, String storedHex) {
        boolean valid = storedHex != null
                && MessageDigest.isEqual(
                        expectedHex.getBytes(StandardCharsets.UTF_8),
                        storedHex.toLowerCase().getBytes(StandardCharsets.UTF_8));
        if (!valid) {
            String traceId = MDC.get("traceId");
            if (traceId == null || traceId.isBlank()) {
                traceId = "integrity-guard";
            }
            operationalLogPort.recordSecurityEvent(new SecurityLogEntry(
                    null,
                    traceId,
                    environment.getProperty("app.backend-strategy", "unknown"),
                    "HMAC_TAMPER_DETECTED",
                    "CRITICAL",
                    "rbac-center",
                    null,
                    table,
                    targetKey,
                    "HMAC-SHA256 verification failed on " + table + " (" + targetKey + "); fail-closed 503",
                    Instant.now()));
            throw new BusinessException(
                    BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE,
                    "核心授权数据完整性签名校验失败（表 " + table + "），系统已按默认拒绝安全阻断",
                    Map.of("table", table, "targetKey", targetKey));
        }
    }

    /**
     * 使用行完整性主密钥计算规范化字段拼接串的十六进制 HMAC-SHA256 摘要。
     *
     * @param canonical 规范化字段拼接字符串
     * @return 64 位小写十六进制 HMAC 摘要
     */
    private String hmacHex(String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(macKey);
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new BusinessException(BusinessErrorCode.DATA_INTEGRITY_UNAVAILABLE, "HMAC 签名计算异常");
        }
    }

    /**
     * 将可空字符串字段归一化为确定性占位符 {@code <null>}，防止空值与空串拼接歧义。
     *
     * @param value 原始字段值
     * @return 非空归一化文本
     */
    private static String nullSafe(String value) {
        return value == null ? "<null>" : value;
    }

    /** 统一截断至毫秒精度，确保数据库 TIMESTAMP(3) 读写往返签名完全稳定。 */
    private static String epochMs(Instant instant) {
        return instant == null ? "<null>" : Long.toString(instant.toEpochMilli());
    }
}
