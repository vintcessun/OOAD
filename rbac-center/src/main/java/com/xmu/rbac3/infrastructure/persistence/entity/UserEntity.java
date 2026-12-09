package com.xmu.rbac3.infrastructure.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/** 对应 {@code sys_user} 表（BCrypt 口令 + AES-256-GCM 姓名/电话/学工号 + 行 HMAC）。 */
@Entity
@Table(name = "sys_user")
public class UserEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 128)
    private String subject;

    @Column(nullable = false, unique = true, length = 128)
    private String username;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "name_ciphertext", nullable = false, length = 1024)
    private String nameCiphertext;

    @Column(name = "name_nonce", nullable = false, length = 32)
    private String nameNonce;

    @Column(name = "name_lookup_hmac", nullable = false, length = 64)
    private String nameLookupHmac;

    @Column(name = "no_ciphertext", length = 512)
    private String noCiphertext;

    @Column(name = "no_nonce", length = 32)
    private String noNonce;

    @Column(name = "no_lookup_hmac", length = 64)
    private String noLookupHmac;

    @Column(name = "phone_ciphertext", length = 512)
    private String phoneCiphertext;

    @Column(name = "phone_nonce", length = 32)
    private String phoneNonce;

    @Column(name = "phone_lookup_hmac", length = 64)
    private String phoneLookupHmac;

    @Column(name = "pii_key_version", nullable = false, length = 32)
    private String piiKeyVersion;

    @Column(name = "department_id", nullable = false)
    private long departmentId;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "token_version", nullable = false)
    private long tokenVersion;

    @Column(name = "user_role_version", nullable = false)
    private long userRoleVersion;

    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword;

    @Column(name = "failed_login_count", nullable = false)
    private int failedLoginCount;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "integrity_mac", nullable = false, length = 64)
    private String integrityMac;

    @Column(name = "mac_key_version", nullable = false, length = 32)
    private String macKeyVersion;

    /** 读取持久化属性 {@code id}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Long getId() { return id; }
    /** 设置持久化属性 {@code id}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setId(Long id) { this.id = id; }
    /** 读取持久化属性 {@code subject}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getSubject() { return subject; }
    /** 设置持久化属性 {@code subject}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setSubject(String subject) { this.subject = subject; }
    /** 读取持久化属性 {@code username}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getUsername() { return username; }
    /** 设置持久化属性 {@code username}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setUsername(String username) { this.username = username; }
    /** 读取持久化属性 {@code passwordHash}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPasswordHash() { return passwordHash; }
    /** 设置持久化属性 {@code passwordHash}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    /** 读取持久化属性 {@code nameCiphertext}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getNameCiphertext() { return nameCiphertext; }
    /** 设置持久化属性 {@code nameCiphertext}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setNameCiphertext(String nameCiphertext) { this.nameCiphertext = nameCiphertext; }
    /** 读取持久化属性 {@code nameNonce}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getNameNonce() { return nameNonce; }
    /** 设置持久化属性 {@code nameNonce}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setNameNonce(String nameNonce) { this.nameNonce = nameNonce; }
    /** 读取持久化属性 {@code nameLookupHmac}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getNameLookupHmac() { return nameLookupHmac; }
    /** 设置持久化属性 {@code nameLookupHmac}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setNameLookupHmac(String nameLookupHmac) { this.nameLookupHmac = nameLookupHmac; }
    /** 读取持久化属性 {@code noCiphertext}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getNoCiphertext() { return noCiphertext; }
    /** 设置持久化属性 {@code noCiphertext}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setNoCiphertext(String noCiphertext) { this.noCiphertext = noCiphertext; }
    /** 读取持久化属性 {@code noNonce}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getNoNonce() { return noNonce; }
    /** 设置持久化属性 {@code noNonce}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setNoNonce(String noNonce) { this.noNonce = noNonce; }
    /** 读取持久化属性 {@code noLookupHmac}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getNoLookupHmac() { return noLookupHmac; }
    /** 设置持久化属性 {@code noLookupHmac}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setNoLookupHmac(String noLookupHmac) { this.noLookupHmac = noLookupHmac; }
    /** 读取持久化属性 {@code phoneCiphertext}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPhoneCiphertext() { return phoneCiphertext; }
    /** 设置持久化属性 {@code phoneCiphertext}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPhoneCiphertext(String phoneCiphertext) { this.phoneCiphertext = phoneCiphertext; }
    /** 读取持久化属性 {@code phoneNonce}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPhoneNonce() { return phoneNonce; }
    /** 设置持久化属性 {@code phoneNonce}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPhoneNonce(String phoneNonce) { this.phoneNonce = phoneNonce; }
    /** 读取持久化属性 {@code phoneLookupHmac}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPhoneLookupHmac() { return phoneLookupHmac; }
    /** 设置持久化属性 {@code phoneLookupHmac}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPhoneLookupHmac(String phoneLookupHmac) { this.phoneLookupHmac = phoneLookupHmac; }
    /** 读取持久化属性 {@code piiKeyVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getPiiKeyVersion() { return piiKeyVersion; }
    /** 设置持久化属性 {@code piiKeyVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setPiiKeyVersion(String piiKeyVersion) { this.piiKeyVersion = piiKeyVersion; }
    /** 读取持久化属性 {@code departmentId}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getDepartmentId() { return departmentId; }
    /** 设置持久化属性 {@code departmentId}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setDepartmentId(long departmentId) { this.departmentId = departmentId; }
    /** 读取持久化属性 {@code status}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getStatus() { return status; }
    /** 设置持久化属性 {@code status}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setStatus(String status) { this.status = status; }
    /** 读取持久化属性 {@code tokenVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getTokenVersion() { return tokenVersion; }
    /** 设置持久化属性 {@code tokenVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setTokenVersion(long tokenVersion) { this.tokenVersion = tokenVersion; }
    /** 读取持久化属性 {@code userRoleVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getUserRoleVersion() { return userRoleVersion; }
    /** 设置持久化属性 {@code userRoleVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setUserRoleVersion(long userRoleVersion) { this.userRoleVersion = userRoleVersion; }
    /** 读取持久化属性 {@code mustChangePassword}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public boolean isMustChangePassword() { return mustChangePassword; }
    /** 设置持久化属性 {@code mustChangePassword}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMustChangePassword(boolean mustChangePassword) { this.mustChangePassword = mustChangePassword; }
    /** 读取持久化属性 {@code failedLoginCount}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public int getFailedLoginCount() { return failedLoginCount; }
    /** 设置持久化属性 {@code failedLoginCount}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setFailedLoginCount(int failedLoginCount) { this.failedLoginCount = failedLoginCount; }
    /** 读取持久化属性 {@code lockedUntil}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getLockedUntil() { return lockedUntil; }
    /** 设置持久化属性 {@code lockedUntil}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setLockedUntil(Instant lockedUntil) { this.lockedUntil = lockedUntil; }
    /** 读取持久化属性 {@code version}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public long getVersion() { return version; }
    /** 设置持久化属性 {@code version}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setVersion(long version) { this.version = version; }
    /** 读取持久化属性 {@code createdAt}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public Instant getCreatedAt() { return createdAt; }
    /** 设置持久化属性 {@code createdAt}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    /** 读取持久化属性 {@code integrityMac}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getIntegrityMac() { return integrityMac; }
    /** 设置持久化属性 {@code integrityMac}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setIntegrityMac(String integrityMac) { this.integrityMac = integrityMac; }
    /** 读取持久化属性 {@code macKeyVersion}（JPA 实体属性访问器，未单独引入 GRASP 原则）。 */
    public String getMacKeyVersion() { return macKeyVersion; }
    /** 设置持久化属性 {@code macKeyVersion}（JPA 实体属性设置器，未单独引入 GRASP 原则）。 */
    public void setMacKeyVersion(String macKeyVersion) { this.macKeyVersion = macKeyVersion; }
}
