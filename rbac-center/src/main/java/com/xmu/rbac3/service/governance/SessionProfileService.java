package com.xmu.rbac3.service.governance;

import com.xmu.rbac3.service.governance.port.SessionProfilePersistencePort;
import com.xmu.rbac3.service.governance.port.SessionProfilePersistencePort.RoleBrief;
import com.xmu.rbac3.service.governance.port.SessionProfilePersistencePort.SessionProfileDataSnapshot;
import com.xmu.rbac3.service.port.governance.SessionProfileUseCase;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import com.xmu.rbac3.service.port.security.CurrentOperatorProvider;
import com.xmu.rbac3.service.port.security.OperatorContext;
import com.xmu.rbac3.service.port.security.SessionAuthzSnapshotPort;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.transaction.annotation.Transactional;

/**
 * 当前管理端登录会话个人档案、只读继承角色来源与权限中心导航树组装服务（零基础设施直接依赖）。
 */
public class SessionProfileService implements SessionProfileUseCase {

    private final SessionProfilePersistencePort persistencePort;
    private final SessionAuthzSnapshotPort sessionAuthzSnapshotPort;
    private final CurrentOperatorProvider operatorProvider;

    /**
     * 装配会话个人档案窄持久化端口、作用域会话快照解析端口与当前操作者提供方。
     *
     * <p>职责：聚焦单一用例「当前登录会话档案与导航树组装」，彻底剥离无关的系统、组织、用户与角色 CRUD 依赖。
     * <p>GRASP：高内聚（High Cohesion）与低耦合（Low Coupling）。
     *
     * @param persistencePort          会话档案只读持久化端口
     * @param sessionAuthzSnapshotPort 作用域会话授权快照端口
     * @param operatorProvider         当前请求操作者提供方
     */
    public SessionProfileService(
            SessionProfilePersistencePort persistencePort,
            SessionAuthzSnapshotPort sessionAuthzSnapshotPort,
            CurrentOperatorProvider operatorProvider) {
        this.persistencePort = persistencePort;
        this.sessionAuthzSnapshotPort = sessionAuthzSnapshotPort;
        this.operatorProvider = operatorProvider;
    }

    /**
     * 读取当前已登录管理端用户的完整个人档案、可激活直接角色、只读继承角色及其直接来源编码与导航菜单树。
     *
     * <p>职责：结合一致性会话快照与全局启用继承图推导每个继承角色的直接来源角色，供前端只读提示“不可跳过父角色单独激活”。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 当前会话完整个人档案与导航树快照
     */
    @Override
    @Transactional(readOnly = true)
    public CurrentSessionProfileResult getCurrentSessionProfile() {
        OperatorContext actor = operatorProvider.requireCurrentOperator();
        CachedSessionAuthzSnapshot snapshot = sessionAuthzSnapshotPort.loadOrComputeSessionSnapshot(
                actor.sessionId(), actor.audienceSystemCode());
        SessionProfileDataSnapshot data = persistencePort.loadVerifiedSessionProfileData(
                actor.userId(), actor.sessionId(), actor.audienceSystemCode(), snapshot);

        Map<Long, RoleBrief> rolesById = data.rolesById();
        Set<Long> enabledRoleIds = rolesById.values().stream()
                .filter(r -> "ENABLED".equals(r.status()))
                .map(RoleBrief::id)
                .collect(Collectors.toUnmodifiableSet());
        Set<Long> activeDirectSet = new LinkedHashSet<>(snapshot.activeDirectRoleIds());

        Map<Long, Set<String>> inheritedSources = new LinkedHashMap<>();
        if (!snapshot.conflict()) {
            for (Long directRoleId : activeDirectSet) {
                RoleBrief directRole = rolesById.get(directRoleId);
                if (directRole == null || !"ENABLED".equals(directRole.status())) {
                    continue;
                }
                Set<Long> closure = RbacDerivationAlgorithms.computeEnabledClosure(
                        List.of(directRoleId), enabledRoleIds, data.globalAdjacency());
                for (Long effId : closure) {
                    if (!activeDirectSet.contains(effId)) {
                        inheritedSources.computeIfAbsent(effId, k -> new LinkedHashSet<>()).add(directRole.code());
                    }
                }
            }
        }
        List<InheritedRoleItem> inheritedRoles = new ArrayList<>();
        for (Map.Entry<Long, Set<String>> entry : inheritedSources.entrySet()) {
            RoleBrief role = rolesById.get(entry.getKey());
            if (role != null) {
                inheritedRoles.add(new InheritedRoleItem(
                        role.id(), role.code(), role.name(), List.copyOf(entry.getValue())));
            }
        }

        return new CurrentSessionProfileResult(
                data.userId(),
                data.subject(),
                data.username(),
                data.decryptedName(),
                data.decryptedNo(),
                data.maskedPhone(),
                data.departmentId(),
                data.departmentCode(),
                data.departmentName(),
                data.departmentPath(),
                data.mustChangePassword(),
                actor.audienceSystemCode(),
                data.sessionId(),
                data.sessionVersion(),
                snapshot.conflict(),
                snapshot.conflictReasons(),
                data.activeRolesView().activatableRoles(),
                data.activeRolesView().activeRoleIds(),
                List.copyOf(inheritedRoles),
                snapshot.effectiveRoleCodes(),
                data.activeRolesView().dynamicConstraints(),
                snapshot.effectiveUiCodes(),
                snapshot.effectiveApiOperationIds(),
                data.centerUiTree());
    }
}
