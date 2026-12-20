package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerRole;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRoleHierarchy;
import com.xmu.rbac3.service.fullpower.domain.FullPowerRolePersistencePort.FullPowerRoleSystemGrantSnapshot;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.log.GrantMutation;
import com.xmu.rbac3.service.port.log.MutationAuditRecorder;
import com.xmu.rbac3.service.port.log.PreserveOperableSuperAdmin;
import com.xmu.rbac3.service.port.role.RoleHierarchyGrantUseCase;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式三（{@code fullpower} 满血模型）：全局角色继承与跨系统 UI 赋权超薄用例服务（零基础设施依赖，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 *
 * <p>仅保留 {@code @Transactional} 事务边界、声明式审计/超管底线切面边界、显式提取 {@link OperatorContext} 与向满血对象
 * （{@link FullPowerRoleHierarchy}、{@link FullPowerRole}）的转发，不在 Service 层编写事务脚本。
 */
public class FullPowerRoleHierarchyService implements RoleHierarchyGrantUseCase {

    private final FullPowerRoleCatalogService catalog;
    private final MutationAuditRecorder auditRecorder;

    /**
     * 装配满血角色目录服务与显式变更审计登记端口。
     *
     * <p>职责：保持极薄的事务入口层，通过目录服务获取已重附加协作者的满血对象并显式传递操作者参数。
     * <p>GRASP：间接（Indirection）。作为共享 Controller 与满血领域对象之间的事务代理边界。
     *
     * @param catalog       满血角色与约束目录服务
     * @param auditRecorder 显式业务变更审计登记端口
     */
    public FullPowerRoleHierarchyService(
            FullPowerRoleCatalogService catalog,
            MutationAuditRecorder auditRecorder) {
        this.catalog = catalog;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 开启只读事务，加载满血角色继承图并由目录服务投影为公共视图。
     *
     * <p>职责：隔离满血领域节点与公共用例返回结果。
     * <p>GRASP：间接（Indirection）。
     *
     * @return 全局角色继承 DAG 视图
     */
    @Override
    @Transactional(readOnly = true)
    public GlobalRoleHierarchyResult getGlobalRoleHierarchy() {
        return catalog.toHierarchyResult(catalog.loadHierarchy());
    }

    /**
     * 开启写事务，执行零 I/O 自环快检后显式传入 {@code actor} 委托满血继承图 {@link FullPowerRoleHierarchy#addInheritanceEdge} 完成加边并登记审计。
     *
     * <p>职责：仅维护事务与审计边界，判环、上界、约束与落库全部由满血对象自主闭环执行。
     * <p>GRASP：间接（Indirection）。
     *
     * @param command 添加角色继承边命令
     */
    @Override
    @Transactional
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_ADDED", objectType = "ROLE_HIERARCHY")
    public void addRoleInheritance(AddRoleInheritanceCommand command) {
        if (command.seniorRoleId() == command.juniorRoleId()) {
            throw new BusinessException(BusinessErrorCode.ROLE_CYCLE, "角色不能继承自身（自环被拒绝）");
        }
        OperatorContext actor = catalog.requireCurrentOperator();
        catalog.loadLockedHierarchy(actor)
                .addInheritanceEdge(actor, command.seniorRoleId(), command.juniorRoleId());
        auditRecorder.recordMutation(
                command.seniorRoleId() + "->" + command.juniorRoleId(),
                "[FullPower] 添加全局继承边",
                Map.of(),
                Map.of("seniorRoleId", command.seniorRoleId(), "juniorRoleId", command.juniorRoleId()));
    }

    /**
     * 开启写事务与超管底线守护，显式传入 {@code actor} 委托满血继承图 {@link FullPowerRoleHierarchy#removeInheritanceEdge} 完成删边并登记审计。
     *
     * <p>职责：缩权路径叠加 {@link PreserveOperableSuperAdmin}，业务行为下沉满血图对象。
     * <p>GRASP：间接（Indirection）。
     *
     * @param command 移除角色继承边命令
     */
    @Override
    @Transactional
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_HIERARCHY_EDGE_REMOVED", objectType = "ROLE_HIERARCHY")
    public void removeRoleInheritance(RemoveRoleInheritanceCommand command) {
        if (command.seniorRoleId() == command.juniorRoleId()) {
            throw new BusinessException(BusinessErrorCode.ROLE_EDGE_NOT_FOUND, "角色继承边不存在");
        }
        OperatorContext actor = catalog.requireCurrentOperator();
        Set<Long> bumped = catalog.loadLockedHierarchy(actor)
                .removeInheritanceEdge(actor, command.seniorRoleId(), command.juniorRoleId());
        auditRecorder.recordMutation(
                command.seniorRoleId() + "->" + command.juniorRoleId(),
                "[FullPower] 移除全局继承边",
                Map.of("seniorRoleId", command.seniorRoleId(), "juniorRoleId", command.juniorRoleId()),
                Map.of("bumpedAncestors", bumped));
    }

    /**
     * 开启只读事务并委托目录服务读取指定角色的系统赋权与溯源视图。
     *
     * <p>职责：委托目录服务查询并转换为公共视图结果。
     * <p>GRASP：间接（Indirection）。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统编码
     * @return 角色系统赋权与溯源视图
     */
    @Override
    @Transactional(readOnly = true)
    public RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode) {
        return catalog.viewRoleSystemGrants(roleId, systemCode);
    }

    /**
     * 开启写事务与超管底线守护，显式传入 {@code actor} 转发至满血角色对象 {@link FullPowerRole#replaceSystemUiGrants} 完成整组赋权替换并登记审计。
     *
     * <p>职责：将 {@code If-Match}、上界、约束与关系 HMAC 落库全部交由满血角色对象自身完成，并在应用层转换为公共用例结果。
     * <p>GRASP：间接（Indirection）与保护变化（Protected Variations）。
     *
     * @param command 整组替换角色系统直接 UI 授权命令
     * @return 更新后的最新赋权视图与新 {@code ETag}
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreserveOperableSuperAdmin
    @GrantMutation(eventType = "ROLE_UI_GRANTS_REPLACED", objectType = "ROLE_UI_GRANT")
    public RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command) {
        OperatorContext actor = catalog.requireCurrentOperator();
        FullPowerRoleSystemGrantSnapshot snap = catalog.loadRoleForSystemGrantUpdate(command.roleId(), command.systemCode())
                .replaceSystemUiGrants(actor, command.systemCode(), command.ifMatchEtag(), command.uiResourceIds());
        RoleSystemGrantViewResult res = catalog.toGrantViewResult(snap);
        auditRecorder.recordMutation(
                res.roleCode() + "@" + res.systemCode(),
                "[FullPower] 满血角色自主更新直接 UI 授权",
                Map.of(),
                Map.of("afterDirectUiIds", res.directUiResourceIds()));
        return res;
    }
}
