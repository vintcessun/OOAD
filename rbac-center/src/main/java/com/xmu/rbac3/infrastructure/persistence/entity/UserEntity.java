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

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public String getNameCiphertext() { return nameCiphertext; }
    public void setNameCiphertext(String nameCiphertext) { this.nameCiphertext = nameCiphertext; }
    public String getNameNonce() { return nameNonce; }
    public void setNameNonce(String nameNonce) { this.nameNonce = nameNonce; }
    public String getNameLookupHmac() { return nameLookupHmac; }
    public void setNameLookupHmac(String nameLookupHmac) { this.nameLookupHmac = nameLookupHmac; }
    public String getNoCiphertext() { return noCiphertext; }
    public void setNoCiphertext(String noCiphertext) { this.noCiphertext = noCiphertext; }
    public String getNoNonce() { return noNonce; }
    public void setNoNonce(String noNonce) { this.noNonce = noNonce; }
    public String getNoLookupHmac() { return noLookupHmac; }
    public void setNoLookupHmac(String noLookupHmac) { this.noLookupHmac = noLookupHmac; }
    public String getPhoneCiphertext() { return phoneCiphertext; }
    public void setPhoneCiphertext(String phoneCiphertext) { this.phoneCiphertext = phoneCiphertext; }
    public String getPhoneNonce() { return phoneNonce; }
    public void setPhoneNonce(String phoneNonce) { this.phoneNonce = phoneNonce; }
    public String getPhoneLookupHmac() { return phoneLookupHmac; }
    public void setPhoneLookupHmac(String phoneLookupHmac) { this.phoneLookupHmac = phoneLookupHmac; }
    public String getPiiKeyVersion() { return piiKeyVersion; }
    public void setPiiKeyVersion(String piiKeyVersion) { this.piiKeyVersion = piiKeyVersion; }
    public long getDepartmentId() { return departmentId; }
    public void setDepartmentId(long departmentId) { this.departmentId = departmentId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public long getTokenVersion() { return tokenVersion; }
    public void setTokenVersion(long tokenVersion) { this.tokenVersion = tokenVersion; }
    public long getUserRoleVersion() { return userRoleVersion; }
    public void setUserRoleVersion(long userRoleVersion) { this.userRoleVersion = userRoleVersion; }
    public boolean isMustChangePassword() { return mustChangePassword; }
    public void setMustChangePassword(boolean mustChangePassword) { this.mustChangePassword = mustChangePassword; }
    public int getFailedLoginCount() { return failedLoginCount; }
    public void setFailedLoginCount(int failedLoginCount) { this.failedLoginCount = failedLoginCount; }
    public Instant getLockedUntil() { return lockedUntil; }
    public void setLockedUntil(Instant lockedUntil) { this.lockedUntil = lockedUntil; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public String getIntegrityMac() { return integrityMac; }
    public void setIntegrityMac(String integrityMac) { this.integrityMac = integrityMac; }
    public String getMacKeyVersion() { return macKeyVersion; }
    public void setMacKeyVersion(String macKeyVersion) { this.macKeyVersion = macKeyVersion; }
}
