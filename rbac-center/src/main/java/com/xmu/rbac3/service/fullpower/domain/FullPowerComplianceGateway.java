package com.xmu.rbac3.service.fullpower.domain;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.util.Map;
import java.util.Set;

/**
 * FullPower 专属合规与授权委派上界协作网关端口（由业务层策略服务实现，不落入 JPA 持久化层）。
 */
public interface FullPowerComplianceGateway {

    /**
     * 校验约束规则草稿的定义结构与参数合法性。
     *
     * @param draft 待校验的约束规则草稿
     */
    void validateConstraintDefinition(ConstraintRuleSpec draft);

    /**
     * 判断规则生效时是否需要复核存量数据或角色图。
     *
     * @param spec 约束规则规约
     * @return 静态规则或 DSD 规则返回 {@code true}
     */
    boolean requiresComplianceCheck(ConstraintRuleSpec spec);

    /**
     * 核验操作者的根部门（{@code /1/}）全局配置写资格。
     *
     * @param actor 当前操作者上下文
     */
    void assertRootDepartmentOperator(OperatorContext actor);

    /**
     * 核验触及内置 {@code SUPER_ADMIN} 角色的操作者同时具备根部门资格与当前会话有效超级管理员身份。
     *
     * @param actor 当前操作者上下文
     */
    void assertSuperAdminForBuiltinRole(OperatorContext actor);

    /**
     * 核验单角色直接赋权新增的 UI 资源未超出操作者会话在目标系统的授权委派上界。
     *
     * @param actor           当前操作者上下文
     * @param systemCode      目标业务系统编码
     * @param newlyAddedUiIds 新增授予的 UI 资源 ID 集合
     */
    void assertDeltaUiWithinCeiling(OperatorContext actor, String systemCode, Set<Long> newlyAddedUiIds);

    /**
     * 核验添加角色继承边后上级角色在各启用系统的新增有效 UI 权限均未超出当前会话授权委派上界。
     *
     * @param actor     当前操作者上下文
     * @param beforeAdj 加边前的全局邻接表
     * @param afterAdj  加边后的候选全局邻接表
     * @param seniorId  上级角色主键 ID
     */
    void assertHierarchyDeltaWithinCeiling(
            OperatorContext actor,
            Map<Long, Set<Long>> beforeAdj,
            Map<Long, Set<Long>> afterAdj,
            long seniorId);

    /**
     * 核验候选继承图及可选的角色直接 UI 授权覆写满足全部启用系统的静态约束与角色-权限约束。
     *
     * @param candidateAdjacency  候选全局继承邻接表
     * @param overrideSystemId    可选被覆写系统 ID
     * @param overrideRoleId      可选被覆写角色 ID
     * @param overrideDirectUiIds 可选被覆写直接 UI ID 集合
     * @param violationCode       违规时抛出的业务错误码
     */
    void assertAllSystemsStaticAndRolePermCompliant(
            Map<Long, Set<Long>> candidateAdjacency,
            Long overrideSystemId,
            Long overrideRoleId,
            Set<Long> overrideDirectUiIds,
            BusinessErrorCode violationCode);
}
