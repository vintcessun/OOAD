package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms;
import com.xmu.rbac3.service.port.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase.RoleSystemGrantViewResult;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.io.Serial;
import java.io.Serializable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 满血领域对象：全局角色（{@code FullPowerRole}）。
 *
 * <p>GRASP：信息专家（Information Expert）。对象可序列化缓存（协作字段标记 {@code transient}），恢复后经 {@link #reattachCollaborators}
 * 即可自主完成指定系统直接 UI 授权的 {@code If-Match} 校验、目录拦截、核心保护、会话委派上界核验、角色权限约束核验与关系 HMAC 落库。
 */
public final class FullPowerRole implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final long id;
    private final String code;
    private final String name;
    private final String status;
    private final boolean builtin;
    private transient FullPowerRoleCollaborators collaborators;

    /**
     * 构造满血角色领域对象。
     *
     * <p>职责：封装角色标识、编码、状态与内置保护标记。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param id      角色主键 ID
     * @param code    角色唯一编码
     * @param name    角色中文名称
     * @param status  角色启用状态
     * @param builtin 是否为内置不可删角色
     */
    public FullPowerRole(long id, String code, String name, String status, boolean builtin) {
        this.id = id;
        this.code = code;
        this.name = name;
        this.status = status;
        this.builtin = builtin;
    }

    /**
     * 读取角色主键 ID（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 角色主键 ID
     */
    public long id() {
        return id;
    }

    /**
     * 读取角色唯一编码（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 角色唯一编码
     */
    public String code() {
        return code;
    }

    /**
     * 读取角色中文名称（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 角色中文名称
     */
    public String name() {
        return name;
    }

    /**
     * 读取角色启用状态（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 角色状态字符串
     */
    public String status() {
        return status;
    }

    /**
     * 判断是否为内置角色（只读访问器，未单独引入 GRASP 原则）。
     *
     * @return 内置角色返回 {@code true}
     */
    public boolean builtin() {
        return builtin;
    }

    /**
     * 在加载或反序列化恢复后重新绑定 {@code transient} 协作端口。
     *
     * @param collaborators 非空的满血角色协作者集合
     * @return 绑定协作者后的当前实例
     */
    public FullPowerRole reattachCollaborators(FullPowerRoleCollaborators collaborators) {
        this.collaborators = Objects.requireNonNull(collaborators, "collaborators must not be null");
        return this;
    }

    /**
     * 判断当前角色对象是否已挂载运行期协作者。
     *
     * @return 已附加协作者返回 {@code true}
     */
    public boolean hasCollaboratorsAttached() {
        return collaborators != null;
    }

    /**
     * 由满血角色对象自主完成指定业务系统直接 UI 授权的整组替换、合规校验与关系 HMAC 持久化。
     *
     * <p>职责：核验 {@code If-Match}（412）、根部门与内置超管保护、拒绝直接授予 {@code DIRECTORY} 节点、守护核心自举资源，
     * 委托合规网关核验当前会话委派上界与角色权限六类约束，最后经持久化端口保存签名关系并推进自身与祖先 {@code closure_version}。
     * <p>GRASP：信息专家（Information Expert）与高内聚（High Cohesion）。满血角色围绕自身标识与内置属性组织全部赋权业务规则。
     *
     * @param systemCode     目标业务系统编码
     * @param ifMatchEtag    客户端携带的强 {@code If-Match} 标签
     * @param requestedUiIds 请求替换后的直接 UI 资源 ID 集合
     * @return 保存后的最新赋权与溯源视图
     */
    public RoleSystemGrantViewResult replaceSystemUiGrants(
            String systemCode,
            String ifMatchEtag,
            Set<Long> requestedUiIds) {
        FullPowerRoleCollaborators deps = requireCollaborators();
        if (ifMatchEtag == null || ifMatchEtag.isBlank()) {
            throw new BusinessException(BusinessErrorCode.PRECONDITION_FAILED, "缺少 If-Match 请求头");
        }
        OperatorContext actor = deps.operatorProvider().requireCurrentOperator();
        deps.complianceGateway().assertRootOperatorAndSuperAdminProtection(actor, builtin);
        if (builtin) {
            deps.persistencePort().lockGlobalGraph();
        }

        long systemId = deps.persistencePort().resolveSystemId(systemCode);
        Set<Long> currentDirect = deps.persistencePort().loadRoleDirectUiIds(systemId, id);
        String currentEtag = RbacDerivationAlgorithms.computeStrongEtag(systemCode, id, currentDirect);
        if (!Objects.equals(currentEtag, ifMatchEtag.trim())) {
            throw new BusinessException(
                    BusinessErrorCode.PRECONDITION_FAILED,
                    "角色授权已被并发修改（ETag 不匹配），请刷新后重试",
                    Map.of("currentEtag", currentEtag));
        }

        Set<Long> normalized = requestedUiIds == null ? Set.of() : new TreeSet<>(requestedUiIds);
        Map<Long, UiNodeSpec> uiTree = deps.persistencePort().loadSystemUiTree(systemId);
        for (Long uiId : normalized) {
            UiNodeSpec node = uiTree.get(uiId);
            if (node == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "包含非本系统的 UI 节点: " + uiId);
            }
            if ("DIRECTORY".equals(node.type())) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "DIRECTORY 目录节点不可直接授予角色");
            }
        }
        if (builtin && "rbac-center".equals(systemCode)) {
            for (UiNodeSpec node : uiTree.values()) {
                if (node.protectedCore() && !"DIRECTORY".equals(node.type()) && !normalized.contains(node.id())) {
                    throw new BusinessException(
                            BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                            "禁止移除 SUPER_ADMIN 在权限中心的核心自举管理权限: " + node.code());
                }
            }
        }

        Set<Long> added = new LinkedHashSet<>(normalized);
        added.removeAll(currentDirect);
        deps.complianceGateway().assertDeltaUiWithinCeiling(actor, systemCode, added);

        Map<Long, Set<Long>> adj = deps.persistencePort().loadGlobalAdjacency();
        deps.complianceGateway().assertAllSystemsStaticAndRolePermCompliant(
                adj, systemId, id, normalized, BusinessErrorCode.ROLE_PERMISSION_CONSTRAINT_VIOLATION);

        Set<Long> affectedAncestors = RbacDerivationAlgorithms.computeAffectedSelfAndAncestors(List.of(id), adj);
        return deps.persistencePort().saveRoleDirectGrantsWithHmacAndBumpAncestors(
                systemId, id, normalized, affectedAncestors);
    }

    /**
     * 获取已附加的运行期协作者，未附加时立即抛出 {@link IllegalStateException}。
     *
     * @return 非空协作者集合
     */
    private FullPowerRoleCollaborators requireCollaborators() {
        if (collaborators == null) {
            throw new IllegalStateException("FullPowerRole collaborators not attached; call reattachCollaborators()");
        }
        return collaborators;
    }
}
