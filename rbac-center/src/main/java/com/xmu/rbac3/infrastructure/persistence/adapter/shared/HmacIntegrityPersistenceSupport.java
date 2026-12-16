package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.xmu.rbac3.infrastructure.persistence.entity.RoleUiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleUiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserRoleJpaRepository;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.FieldEncryptionPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.RowIntegrityMacPort;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;

/**
 * 关系库核心安全表（{@code sys_user}、{@code sys_user_role}、{@code sys_role_ui_resource}）行级 HMAC-SHA256 验签、重签与敏感字段解密持久化辅助组件。
 *
 * <p>设计边界：专职处理三张防篡改核心表的密码学完整性核验与 PII 解密，不暴露底层 JPA Repository，也不执行任何业务规则裁决。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class HmacIntegrityPersistenceSupport {

    private final UserRoleJpaRepository userRoleRepo;
    private final RoleUiResourceJpaRepository roleUiRepo;
    private final FieldEncryptionPort fieldEncryptionPort;
    private final RowIntegrityMacPort rowIntegrityMacPort;

    /**
     * 装配用户角色关系仓储、角色 UI 授权仓储及字段加密与行完整性签名端口。
     *
     * <p>职责：收拢三表 HMAC 验签与用户敏感列解密所需的最小持久化与密码学依赖。
     * <p>GRASP：高内聚（High Cohesion）与保护变化（Protected Variations）。将底层行签名字段拼接顺序与密钥版本管理集中在一处，
     * 隔离表列结构演进对上层适配器与用例服务的影响。
     *
     * @param userRoleRepo        用户-角色指派关系 JPA 仓储
     * @param roleUiRepo          角色-系统 UI 授权关系 JPA 仓储
     * @param fieldEncryptionPort 用户敏感字段 AES-256-GCM 加解密端口
     * @param rowIntegrityMacPort 核心表行级 HMAC-SHA256 签名与验签端口
     */
    public HmacIntegrityPersistenceSupport(
            UserRoleJpaRepository userRoleRepo,
            RoleUiResourceJpaRepository roleUiRepo,
            FieldEncryptionPort fieldEncryptionPort,
            RowIntegrityMacPort rowIntegrityMacPort) {
        this.userRoleRepo = userRoleRepo;
        this.roleUiRepo = roleUiRepo;
        this.fieldEncryptionPort = fieldEncryptionPort;
        this.rowIntegrityMacPort = rowIntegrityMacPort;
    }

    /**
     * 核验单个用户实体行的 HMAC-SHA256 防篡改签名，签名失配时立即抛出 {@code 503 DATA_INTEGRITY_UNAVAILABLE}（Fail-closed）。
     *
     * <p>职责：在业务读取或更新 {@code sys_user} 记录前验证全部受保护列未被库外篡改。
     * <p>GRASP：信息专家（Information Expert）。直接对接 {@link UserEntity} 持久化字段与 {@link RowIntegrityMacPort} 完成验签。
     *
     * @param user 待校验的用户持久化实体
     */
    public void verifyUserIntegrity(UserEntity user) {
        rowIntegrityMacPort.verifyUserRowOrFailClosed(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                user.getPasswordHash(),
                user.getNameCiphertext(),
                user.getNameNonce(),
                user.getNoCiphertext(),
                user.getNoNonce(),
                user.getPhoneCiphertext(),
                user.getPhoneNonce(),
                user.getPiiKeyVersion(),
                user.getDepartmentId(),
                user.getStatus(),
                user.getTokenVersion(),
                user.getUserRoleVersion(),
                user.isMustChangePassword(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                user.getCreatedAt(),
                user.getIntegrityMac(),
                user.getMacKeyVersion());
    }

    /**
     * 使用当前活跃 MAC 密钥版本重新计算并回填用户实体行的 {@code integrity_mac} 与 {@code mac_key_version}。
     *
     * <p>职责：在创建用户、修改口令、推进 {@code tokenVersion} 或更新失败锁定计数后同步重签用户行。
     * <p>GRASP：信息专家（Information Expert）。保证每次合法修改受保护列后行签名与最新列值严格一致。
     *
     * @param user 已完成字段修改、待保存落库的用户实体
     */
    public void resignUserRow(UserEntity user) {
        String keyVer = rowIntegrityMacPort.currentMacKeyVersion();
        user.setMacKeyVersion(keyVer);
        user.setIntegrityMac(rowIntegrityMacPort.signUserRow(
                user.getSubject(),
                user.getUsername(),
                user.getPasswordHash(),
                user.getNameCiphertext(),
                user.getNameNonce(),
                user.getNoCiphertext(),
                user.getNoNonce(),
                user.getPhoneCiphertext(),
                user.getPhoneNonce(),
                user.getPiiKeyVersion(),
                user.getDepartmentId(),
                user.getStatus(),
                user.getTokenVersion(),
                user.getUserRoleVersion(),
                user.isMustChangePassword(),
                user.getFailedLoginCount(),
                user.getLockedUntil(),
                user.getCreatedAt(),
                keyVer));
    }

    /**
     * 查询指定用户的全部直接角色指派关系，并对每一行强制执行 HMAC-SHA256 防篡改验签。
     *
     * <p>职责：阻断绕过应用层直接向 {@code sys_user_role} 插入非法提权关系的行为。
     * <p>GRASP：信息专家（Information Expert）与保护变化（Protected Variations）。向调用方统一交付已通过完整性核验的用户角色行列表。
     *
     * @param userId 目标用户主键 ID
     * @return 已通过逐行 HMAC 验签的用户直接角色关系列表
     */
    public List<UserRoleEntity> loadVerifiedUserRoles(long userId) {
        List<UserRoleEntity> rows = userRoleRepo.findByUserId(userId);
        for (UserRoleEntity row : rows) {
            rowIntegrityMacPort.verifyUserRoleOrFailClosed(
                    row.getUserId(),
                    row.getRoleId(),
                    row.getAssignedBy(),
                    row.getAssignedAt(),
                    row.getIntegrityMac(),
                    row.getMacKeyVersion());
        }
        return rows;
    }

    /**
     * 查询指定业务系统的全部角色直接 UI 授权记录，逐行校验 HMAC-SHA256 签名后按 {@code roleId -> Set<uiResourceId>} 聚合返回。
     *
     * <p>职责：确保进入权限展开、会话快照或约束校验的每一条角色赋权关系均经过密码学防篡改校验。
     * <p>GRASP：信息专家（Information Expert）。直接基于 {@code sys_role_ui_resource} 表行与签名端口产出可信赋权映射。
     *
     * @param systemId 目标业务系统主键 ID
     * @return 经逐行验签的角色直接 UI 资源 ID 映射表
     */
    public Map<Long, Set<Long>> loadVerifiedDirectGrantsBySystem(long systemId) {
        List<RoleUiResourceEntity> rows = roleUiRepo.findByIdSystemId(systemId);
        Map<Long, Set<Long>> byRole = new HashMap<>();
        for (RoleUiResourceEntity grant : rows) {
            rowIntegrityMacPort.verifyRoleUiGrantOrFailClosed(
                    grant.getId().getSystemId(),
                    grant.getId().getRoleId(),
                    grant.getId().getUiResourceId(),
                    grant.getId().getUiResourceId() >= 0 ? grant.getGrantedAt() : grant.getGrantedAt(),
                    grant.getIntegrityMac(),
                    grant.getMacKeyVersion());
            byRole.computeIfAbsent(grant.getId().getRoleId(), k -> new LinkedHashSet<>())
                    .add(grant.getId().getUiResourceId());
        }
        return byRole;
    }

    /**
     * 构造并签名一条新的角色直接 UI 授权持久化实体。
     *
     * <p>职责：封装 {@code sys_role_ui_resource} 复合主键、毫秒级时间戳与关系行 HMAC-SHA256 签名构造，消除多范式适配器重复拼装签名。
     * <p>GRASP：创建者（Creator）。本组件持有关系签名规则与当前 MAC 密钥版本，最适合创建签名完备的授权关系实体。
     *
     * @param systemId     业务系统主键 ID
     * @param roleId       角色主键 ID
     * @param uiResourceId 直接授予的 {@code MENU}/{@code BUTTON} 资源 ID
     * @param grantedAt    已截断至毫秒精度的授权时间
     * @return 已填充 {@code integrity_mac} 与 {@code mac_key_version} 的授权实体
     */
    public RoleUiResourceEntity buildSignedRoleUiGrant(
            long systemId,
            long roleId,
            long uiResourceId,
            Instant grantedAt) {
        String keyVer = rowIntegrityMacPort.currentMacKeyVersion();
        RoleUiResourceEntity entity = new RoleUiResourceEntity();
        entity.setId(new RoleUiResourceEntity.GrantKey(systemId, roleId, uiResourceId));
        entity.setGrantedAt(grantedAt);
        entity.setMacKeyVersion(keyVer);
        entity.setIntegrityMac(rowIntegrityMacPort.signRoleUiGrantRelation(
                systemId, roleId, uiResourceId, grantedAt, keyVer));
        return entity;
    }

    /**
     * 构造并签名一条新的用户-角色指派持久化实体。
     *
     * <p>职责：为 {@code sys_user_role} 新关系计算绑定用户、角色、指派人与时间戳的防篡改 HMAC。
     * <p>GRASP：创建者（Creator）。统一封装用户角色关系签名生成，防止漏签或字段顺序不一致。
     *
     * @param userId     用户主键 ID
     * @param roleId     角色主键 ID
     * @param assignedBy 指派操作者用户 ID（初始化自举允许为 {@code null}）
     * @param assignedAt 已截断至毫秒精度的指派时间
     * @return 已签名的用户角色关系实体
     */
    public UserRoleEntity buildSignedUserRole(
            long userId,
            long roleId,
            Long assignedBy,
            Instant assignedAt) {
        String keyVer = rowIntegrityMacPort.currentMacKeyVersion();
        UserRoleEntity entity = new UserRoleEntity();
        entity.setUserId(userId);
        entity.setRoleId(roleId);
        entity.setAssignedBy(assignedBy);
        entity.setAssignedAt(assignedAt);
        entity.setMacKeyVersion(keyVer);
        entity.setIntegrityMac(rowIntegrityMacPort.signUserRoleRelation(
                userId, roleId, assignedBy, assignedAt, keyVer));
        return entity;
    }

    /**
     * 解密用户实体中的加密姓名（{@code name}）字段。
     *
     * <p>职责：使用绑定 {@code sys_user|subject|name|keyVersion} AAD 的 AES-256-GCM 验证认证标签并还原姓名明文。
     * <p>GRASP：间接（Indirection）。封装用户实体加密列到 {@link FieldEncryptionPort} 的调用细节。
     *
     * @param user 已通过行级 HMAC 验签的用户实体
     * @return 解密后的用户真实姓名；若列为空则返回 {@code null}
     */
    public String decryptUserName(UserEntity user) {
        return fieldEncryptionPort.decryptUserPii(
                user.getSubject(),
                "name",
                user.getNameCiphertext(),
                user.getNameNonce(),
                user.getPiiKeyVersion());
    }

    /**
     * 解密用户实体中的加密学工号（{@code no}）字段，若为空则回退至登录用户名。
     *
     * <p>职责：安全还原对外组织目录展示与查询匹配的工号标识。
     * <p>GRASP：间接（Indirection）。集中处理学工号 AAD 解密与空值回退规则。
     *
     * @param user 已通过行级 HMAC 验签的用户实体
     * @return 解密后的学工号或回退用户名
     */
    public String decryptUserNumberOrUsername(UserEntity user) {
        String no = fieldEncryptionPort.decryptUserPii(
                user.getSubject(),
                "no",
                user.getNoCiphertext(),
                user.getNoNonce(),
                user.getPiiKeyVersion());
        return no == null ? user.getUsername() : no;
    }

    /**
     * 解密用户实体中的加密手机号（{@code phone}）字段并执行中间四位掩码脱敏。
     *
     * <p>职责：面向管理工作台与个人档案展示统一输出脱敏手机号，杜绝管理接口返回完整明文手机号。
     * <p>GRASP：间接（Indirection）与信息专家（Information Expert）。
     *
     * @param user 已通过行级 HMAC 验签的用户实体
     * @return 脱敏后的手机号；若未登记手机号则返回空字符串
     */
    public String decryptMaskedUserPhone(UserEntity user) {
        if (user.getPhoneCiphertext() == null || user.getPhoneCiphertext().isBlank()) {
            return "";
        }
        String rawPhone = fieldEncryptionPort.decryptUserPii(
                user.getSubject(),
                "phone",
                user.getPhoneCiphertext(),
                user.getPhoneNonce(),
                user.getPiiKeyVersion());
        return rawPhone == null ? "" : fieldEncryptionPort.maskPhone(rawPhone);
    }
}
