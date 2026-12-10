package com.xmu.rbac3.service.shared.policy;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.ApiMappingSpec;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 供共享业务策略层执行授权委派上界、RBAC2 静态约束合规、动态会话授权推导与最后可操作超级管理员守护的不可变快照值对象集合。
 *
 * <p>设计边界：仅承载从持久化层验签读取后的纯内存业务状态，零 JPA Entity、零 Spring Data 依赖，
 * 实现“持久化层只负责读取可信数据快照、纯领域策略层只负责规则推导与裁决”的清晰职责分离。
 */
public final class RbacComplianceSnapshots {

    /**
     * 私有构造器，禁止实例化静态快照命名空间工具类。
     */
    private RbacComplianceSnapshots() {
    }

    /**
     * 单个启用业务系统的 UI 树与角色直接授权快照（用于计算继承边变更带来的跨系统有效权限增量与会话授权上界）。
     */
    public record SystemUiGrantSnapshot(
            long systemId,
            String systemCode,
            Map<Long, UiNodeSpec> uiNodes,
            Map<Long, Set<Long>> directGrantsByRole
    ) {
        /**
         * 校验并防御性封装系统 UI 树与角色直接授权快照。
         */
        public SystemUiGrantSnapshot {
            Objects.requireNonNull(systemCode, "systemCode must not be null");
            uiNodes = Map.copyOf(uiNodes);
            directGrantsByRole = Map.copyOf(directGrantsByRole);
        }
    }

    /**
     * 单个非删除用户的经 HMAC 验签直接指派角色快照。
     */
    public record UserDirectRoleSnapshot(
            long userId,
            Set<Long> directRoleIds
    ) {
        /**
         * 防御性复制用户直接指派角色 ID 集合。
         */
        public UserDirectRoleSnapshot {
            directRoleIds = Set.copyOf(directRoleIds);
        }
    }

    /**
     * 单个启用业务系统用于静态约束与角色-权限约束评估的快照。
     */
    public record SystemStaticConstraintSnapshot(
            long systemId,
            String systemCode,
            Set<String> enabledSwitchCategories,
            List<ConstraintRuleSpec> rules,
            Map<Long, UiNodeSpec> uiNodes,
            Map<Long, Set<Long>> directGrantsByRole
    ) {
        /**
         * 校验并封装系统约束开关、规则列表及 UI 授权快照。
         */
        public SystemStaticConstraintSnapshot {
            Objects.requireNonNull(systemCode, "systemCode must not be null");
            enabledSwitchCategories = Set.copyOf(enabledSwitchCategories);
            rules = List.copyOf(rules);
            uiNodes = Map.copyOf(uiNodes);
            directGrantsByRole = Map.copyOf(directGrantsByRole);
        }
    }

    /**
     * 全局静态用户-角色约束与各启用系统角色-权限约束的完整评估快照。
     */
    public record GlobalStaticComplianceSnapshot(
            Set<Long> allRoleIds,
            Set<Long> enabledRoleIds,
            List<UserDirectRoleSnapshot> nonDeletedUsers,
            List<SystemStaticConstraintSnapshot> enabledSystems
    ) {
        /**
         * 防御性复制全局角色、用户直接指派与启用系统静态约束快照。
         */
        public GlobalStaticComplianceSnapshot {
            allRoleIds = Set.copyOf(allRoleIds);
            enabledRoleIds = Set.copyOf(enabledRoleIds);
            nonDeletedUsers = List.copyOf(nonDeletedUsers);
            enabledSystems = List.copyOf(enabledSystems);
        }
    }

    /**
     * 根部门（{@code /1/}）活动用户的直接启用角色候选快照（用于核验最后一位可正常激活登录的超级管理员）。
     */
    public record RootAdminCandidateSnapshot(
            long userId,
            List<Long> directEnabledRoleIds
    ) {
        /**
         * 防御性复制根部门候选管理员的直接启用角色列表。
         */
        public RootAdminCandidateSnapshot {
            directEnabledRoleIds = List.copyOf(directEnabledRoleIds);
        }
    }

    /**
     * 守护权限中心最后一位可操作 {@code SUPER_ADMIN} 所需的最小状态快照。
     */
    public record OperableSuperAdminSnapshot(
            boolean rbacCenterEnabled,
            Long superAdminRoleId,
            Map<Long, Set<Long>> globalAdjacency,
            Set<Long> enabledRoleIds,
            Map<Long, UiNodeSpec> centerUiNodes,
            Map<Long, Set<Long>> centerDirectGrants,
            Set<String> centerEnabledSwitches,
            List<ConstraintRuleSpec> centerRules,
            List<RootAdminCandidateSnapshot> activeRootDepartmentUsers
    ) {
        /**
         * 防御性复制权限中心超级管理员底线校验快照。
         */
        public OperableSuperAdminSnapshot {
            globalAdjacency = Map.copyOf(globalAdjacency);
            enabledRoleIds = Set.copyOf(enabledRoleIds);
            centerUiNodes = Map.copyOf(centerUiNodes);
            centerDirectGrants = Map.copyOf(centerDirectGrants);
            centerEnabledSwitches = Set.copyOf(centerEnabledSwitches);
            centerRules = List.copyOf(centerRules);
            activeRootDepartmentUsers = List.copyOf(activeRootDepartmentUsers);
        }
    }

    /**
     * 持久化层（JPA 或 R2DBC）验签读取后的单会话授权推导原始输入快照（不含任何动态约束冲突结论或推导结果）。
     */
    public record SessionAuthzInputSnapshot(
            long userId,
            String subject,
            String username,
            String decryptedName,
            long tokenVersion,
            long sessionId,
            long sessionVersion,
            String systemCode,
            long systemGrantVersion,
            Map<Long, String> roleCodesById,
            Map<Long, Long> activeRoleClosureVersions,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> globalAdjacency,
            Map<Long, UiNodeSpec> uiNodes,
            Map<Long, Set<Long>> directGrantsByRole,
            List<Long> verifiedUserDirectRoleIds,
            List<Long> recordedActiveDirectRoleIds,
            List<ApiMappingSpec> apiMappings,
            Set<String> enabledSwitchCategories,
            List<ConstraintRuleSpec> systemRules
    ) {
        /**
         * 对单会话原始输入快照的全部集合与映射执行防御性拷贝。
         */
        public SessionAuthzInputSnapshot {
            Objects.requireNonNull(subject, "subject must not be null");
            Objects.requireNonNull(systemCode, "systemCode must not be null");
            roleCodesById = Map.copyOf(roleCodesById);
            activeRoleClosureVersions = Map.copyOf(activeRoleClosureVersions);
            enabledRoleIds = Set.copyOf(enabledRoleIds);
            globalAdjacency = Map.copyOf(globalAdjacency);
            uiNodes = Map.copyOf(uiNodes);
            directGrantsByRole = Map.copyOf(directGrantsByRole);
            verifiedUserDirectRoleIds = List.copyOf(verifiedUserDirectRoleIds);
            recordedActiveDirectRoleIds = List.copyOf(recordedActiveDirectRoleIds);
            apiMappings = List.copyOf(apiMappings);
            enabledSwitchCategories = Set.copyOf(enabledSwitchCategories);
            systemRules = List.copyOf(systemRules);
        }
    }
}
