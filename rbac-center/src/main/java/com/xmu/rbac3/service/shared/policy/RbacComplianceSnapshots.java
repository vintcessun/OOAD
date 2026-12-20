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
            List<SystemStaticConstraintSnapshot> enabledSystems,
            Set<String> globalSwitches,
            List<ConstraintRuleSpec> globalRules,
            Map<Long, String> roleCodes
    ) {
        /**
         * 防御性复制全局角色、用户直接指派与启用系统静态约束快照。
         */
        public GlobalStaticComplianceSnapshot {
            allRoleIds = Set.copyOf(allRoleIds);
            enabledRoleIds = Set.copyOf(enabledRoleIds);
            nonDeletedUsers = List.copyOf(nonDeletedUsers);
            enabledSystems = List.copyOf(enabledSystems);
            globalSwitches = Set.copyOf(globalSwitches);
            globalRules = List.copyOf(globalRules);
            roleCodes = Map.copyOf(roleCodes);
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

    /**
     * 供鉴权模拟与解释使用的轻量角色元数据快照。
     *
     * @param id             角色主键 ID
     * @param code           角色唯一编码
     * @param name           角色中文名称
     * @param status         角色持久化启用状态
     * @param closureVersion 角色当前闭包版本号
     */
    public record SimulationRoleMeta(
            long id,
            String code,
            String name,
            String status,
            long closureVersion
    ) {
        /**
         * 校验模拟角色关键字段非空。
         */
        public SimulationRoleMeta {
            Objects.requireNonNull(code, "code must not be null");
            Objects.requireNonNull(name, "name must not be null");
            Objects.requireNonNull(status, "status must not be null");
        }
    }

    /**
     * 供鉴权模拟按 {@code operationId} 或 {@code method + pathTemplate} 匹配的受控 API 路由与 UI 映射规约。
     *
     * @param operationId  API 操作唯一标识
     * @param method       HTTP 动词
     * @param pathTemplate 路由模板
     * @param enabled      API 是否启用
     * @param accessPolicy 访问策略（{@code PUBLIC} / {@code AUTHENTICATED} / {@code PROTECTED}）
     * @param mappedUiIds  绑定的同系统 UI 资源 ID 集合
     */
    public record SimulationApiRouteSpec(
            String operationId,
            String method,
            String pathTemplate,
            boolean enabled,
            String accessPolicy,
            Set<Long> mappedUiIds
    ) {
        /**
         * 防御性封装受控 API 映射关联的 UI 资源 ID 集合。
         */
        public SimulationApiRouteSpec {
            Objects.requireNonNull(operationId, "operationId must not be null");
            Objects.requireNonNull(method, "method must not be null");
            Objects.requireNonNull(pathTemplate, "pathTemplate must not be null");
            Objects.requireNonNull(accessPolicy, "accessPolicy must not be null");
            mappedUiIds = Set.copyOf(mappedUiIds);
        }
    }

    /**
     * 经版本一致性核验与三表 {@code HMAC-SHA256} 验签后的鉴权模拟/解释纯内存输入快照（{@code AUTHZ-01}）。
     *
     * @param systemId                   目标系统主键 ID
     * @param systemCode                 目标系统编码
     * @param systemStatus               目标系统状态
     * @param systemGrantVersion         目标系统授权版本号
     * @param userId                     被查用户主键 ID
     * @param userSubject                被查用户永久主体标识
     * @param userStatus                 被查用户状态
     * @param userDepartmentPath         被查用户归属部门物化路径
     * @param rolesById                  全局角色元数据字典
     * @param enabledRoleIds             全局启用角色 ID 集合
     * @param globalAdjacency            全局角色继承邻接表
     * @param verifiedUserDirectRoleIds  经 HMAC 验签的用户直接指派角色 ID 列表
     * @param sessionRecordedRoleIds     可选参考会话已记录的激活直接角色 ID 列表（未传 {@code sessionId} 时为 {@code null}）
     * @param uiNodes                    目标系统完整 UI 资源树字典
     * @param verifiedDirectGrantsByRole 经 HMAC 验签的目标系统角色直接 UI 授权映射
     * @param apiRoutes                  目标系统已登记的受控 API 与 UI 映射列表
     * @param enabledSwitchCategories    目标系统已开启的 6 类约束开关集合
     * @param systemRules                目标系统的约束规则规约列表
     */
    public record AuthorizationSimulationInputSnapshot(
            long systemId,
            String systemCode,
            String systemStatus,
            long systemGrantVersion,
            long userId,
            String userSubject,
            String userStatus,
            String userDepartmentPath,
            Map<Long, SimulationRoleMeta> rolesById,
            Set<Long> enabledRoleIds,
            Map<Long, Set<Long>> globalAdjacency,
            List<Long> verifiedUserDirectRoleIds,
            List<Long> sessionRecordedRoleIds,
            Map<Long, UiNodeSpec> uiNodes,
            Map<Long, Set<Long>> verifiedDirectGrantsByRole,
            List<SimulationApiRouteSpec> apiRoutes,
            Set<String> enabledSwitchCategories,
            List<ConstraintRuleSpec> systemRules
    ) {
        /**
         * 对鉴权模拟快照的全部集合与字典执行防御性不可变复制。
         */
        public AuthorizationSimulationInputSnapshot {
            Objects.requireNonNull(systemCode, "systemCode must not be null");
            Objects.requireNonNull(systemStatus, "systemStatus must not be null");
            Objects.requireNonNull(userSubject, "userSubject must not be null");
            Objects.requireNonNull(userStatus, "userStatus must not be null");
            Objects.requireNonNull(userDepartmentPath, "userDepartmentPath must not be null");
            rolesById = Map.copyOf(rolesById);
            enabledRoleIds = Set.copyOf(enabledRoleIds);
            globalAdjacency = Map.copyOf(globalAdjacency);
            verifiedUserDirectRoleIds = List.copyOf(verifiedUserDirectRoleIds);
            sessionRecordedRoleIds = sessionRecordedRoleIds == null ? null : List.copyOf(sessionRecordedRoleIds);
            uiNodes = Map.copyOf(uiNodes);
            verifiedDirectGrantsByRole = Map.copyOf(verifiedDirectGrantsByRole);
            apiRoutes = List.copyOf(apiRoutes);
            enabledSwitchCategories = Set.copyOf(enabledSwitchCategories);
            systemRules = List.copyOf(systemRules);
        }
    }
}
