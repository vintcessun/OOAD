package com.xmu.rbac3.infrastructure.persistence.adapter.governance;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.RbacSnapshotPersistenceLoader;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.RoleJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.SessionJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.UiResourceJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.SystemJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.governance.port.SessionProfilePersistencePort;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.governance.SessionProfileUseCase.SessionUiNodeItem;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 当前管理端登录会话个人档案只读持久化适配器（单一职责实现 {@link SessionProfilePersistencePort}，零业务策略耦合）。
 */
public class JpaSessionProfileGovernanceAdapter implements SessionProfilePersistencePort {

    private final UserJpaRepository userRepo;
    private final DepartmentJpaRepository departmentRepo;
    private final SessionJpaRepository sessionRepo;
    private final RoleJpaRepository roleRepo;
    private final SystemJpaRepository systemRepo;
    private final UiResourceJpaRepository uiResourceRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final RbacSnapshotPersistenceLoader snapshotLoader;

    /**
     * 装配会话个人档案读取所需的只读 JPA 仓储、行级 HMAC 验签解密组件与快照加载组件。
     *
     * <p>职责：聚焦当前会话档案与中心导航树数据的关系库读取与行级验签，不掺杂任何领域策略裁决。
     * <p>GRASP：保护变化（Protected Variations）与高内聚（High Cohesion）。
     *
     * @param userRepo       用户主表仓储
     * @param departmentRepo 部门表仓储
     * @param sessionRepo    会话表仓储
     * @param roleRepo       全局角色表仓储
     * @param systemRepo     业务系统表仓储
     * @param uiResourceRepo UI 资源树表仓储
     * @param hmacSupport    用户行 HMAC 验签与 PII 解密组件
     * @param snapshotLoader 快照加载组件
     */
    public JpaSessionProfileGovernanceAdapter(
            UserJpaRepository userRepo,
            DepartmentJpaRepository departmentRepo,
            SessionJpaRepository sessionRepo,
            RoleJpaRepository roleRepo,
            SystemJpaRepository systemRepo,
            UiResourceJpaRepository uiResourceRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            RbacSnapshotPersistenceLoader snapshotLoader) {
        this.userRepo = userRepo;
        this.departmentRepo = departmentRepo;
        this.sessionRepo = sessionRepo;
        this.roleRepo = roleRepo;
        this.systemRepo = systemRepo;
        this.uiResourceRepo = uiResourceRepo;
        this.hmacSupport = hmacSupport;
        this.snapshotLoader = snapshotLoader;
    }

    /**
     * 按当前操作者与会话快照读取经 HMAC 验签解密的用户个人档案、会话激活角色视图与中心界面资源树。
     *
     * <p>GRASP：信息专家（Information Expert）与保护变化（Protected Variations）。
     */
    @Override
    public SessionProfileDataSnapshot loadVerifiedSessionProfileData(
            long userId,
            long sessionId,
            String audienceSystemCode,
            CachedSessionAuthzSnapshot snapshot) {
        UserEntity user = userRepo.findById(userId)
                .filter(u -> !"DELETED".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "用户不存在: " + userId));
        hmacSupport.verifyUserIntegrity(user);
        DepartmentEntity dept = departmentRepo.findById(user.getDepartmentId())
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在"));
        SessionEntity session = sessionRepo.findById(sessionId)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "会话不存在"));

        SessionActiveRolesResult activeView = snapshotLoader.assembleSessionActiveRolesView(
                session.getId(),
                session.getVersion(),
                audienceSystemCode,
                snapshot.conflict(),
                snapshot.conflictReasons(),
                snapshot.activatableDirectRoleIds(),
                snapshot.activeDirectRoleIds(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds());

        Map<Long, RoleBrief> rolesById = new LinkedHashMap<>();
        for (RoleEntity r : roleRepo.findAllByOrderByIdAsc()) {
            rolesById.put(r.getId(), new RoleBrief(r.getId(), r.getCode(), r.getName(), r.getStatus()));
        }

        SystemEntity centerSys = systemRepo.findByCode(audienceSystemCode)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.SYSTEM_NOT_FOUND, "业务系统不存在: " + audienceSystemCode));
        Set<String> effectiveUiCodeSet = new HashSet<>(snapshot.effectiveUiCodes());
        List<SessionUiNodeItem> centerUiTree = uiResourceRepo.findBySystemIdOrderByIdAsc(centerSys.getId()).stream()
                .map(ui -> new SessionUiNodeItem(
                        ui.getId(),
                        ui.getParentId(),
                        ui.getType(),
                        ui.getCode(),
                        ui.getLabelZh(),
                        ui.getFrontendPath(),
                        ui.getStatus(),
                        effectiveUiCodeSet.contains(ui.getCode())))
                .toList();

        return new SessionProfileDataSnapshot(
                user.getId(),
                user.getSubject(),
                user.getUsername(),
                hmacSupport.decryptUserName(user),
                hmacSupport.decryptUserNumberOrUsername(user),
                hmacSupport.decryptMaskedUserPhone(user),
                dept.getId(),
                dept.getCode(),
                dept.getName(),
                dept.getPath(),
                user.isMustChangePassword(),
                session.getId(),
                session.getVersion(),
                activeView,
                Map.copyOf(rolesById),
                snapshotLoader.loadGlobalAdjacency(),
                centerUiTree);
    }
}
