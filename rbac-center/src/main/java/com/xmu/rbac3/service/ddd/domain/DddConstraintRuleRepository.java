package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.constraint.Rbac2ConstraintContracts.ConstraintRuleSpec;
import com.xmu.rbac3.service.shared.policy.RbacComplianceSnapshots.GlobalStaticComplianceSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DDD 专属 RBAC2 约束规则与系统约束类别开关领域仓储接口（零 {@code *UseCase} 应用层 DTO 依赖）。
 */
public interface DddConstraintRuleRepository {

    /**
     * DDD 领域系统约束总开关与规则列表快照。
     */
    record DomainSystemConstraintsSnapshot(
            long systemId,
            String systemCode,
            String systemName,
            Map<String, Boolean> switches,
            Map<String, Long> switchVersions,
            List<ConstraintRuleSpec> rules
    ) {
    }

    /**
     * 获取 L3 全局静态约束与图协调悲观锁。
     */
    void acquireGlobalGraphLock();

    /**
     * 读取当前全局角色继承邻接表供静态约束评估使用。
     *
     * @return 全局角色继承邻接表
     */
    Map<Long, Set<Long>> loadGlobalAdjacency();

    /**
     * 加载经三表 HMAC 验签的全局静态合规评估快照。
     *
     * @return 全局静态约束评估快照
     */
    GlobalStaticComplianceSnapshot loadGlobalStaticComplianceSnapshot();

    /**
     * 按主键加载单条约束规则聚合根，不存在时抛出 {@code CONSTRAINT_NOT_FOUND}。
     *
     * @param constraintId 约束规则主键 ID
     * @return 约束规则聚合根
     */
    ConstraintRuleAggregate loadConstraintAggregate(long constraintId);

    /**
     * 校验引用成员存在性、持久化新约束规则及其成员子表记录，并推进目标系统的 {@code system_grant_version}。
     *
     * @param draft 经结构校验通过的约束规则草稿
     * @return 已落库的约束规则规约
     */
    ConstraintRuleSpec persistNewConstraint(ConstraintRuleSpec draft);

    /**
     * 将指定约束规则持久化更新为启用态，并推进所属系统的 {@code system_grant_version}。
     *
     * @param constraintId 约束规则主键 ID
     * @return 更新后的约束规则规约
     */
    ConstraintRuleSpec enableConstraintRule(long constraintId);

    /**
     * 将指定约束规则持久化更新为停用态，并推进所属系统的 {@code system_grant_version}。
     *
     * @param constraintId 约束规则主键 ID
     * @return 更新后的约束规则规约
     */
    ConstraintRuleSpec disableConstraintRule(long constraintId);

    /**
     * 物理删除已处于停用态的约束规则及其关联成员记录。
     *
     * @param constraintId 约束规则主键 ID
     */
    void removeDisabledConstraint(long constraintId);

    /**
     * 核对乐观锁版本后更新系统单类约束总开关目标状态，并推进系统的 {@code system_grant_version}。
     *
     * @param systemId        业务系统主键 ID
     * @param category        约束开关类别名
     * @param targetEnabled   客户端请求设置的目标开关状态值
     * @param expectedVersion 预期乐观锁版本号
     * @return 更新后该系统的全部 6 类约束开关状态映射
     */
    Map<String, Boolean> updateSystemSwitch(
            long systemId,
            String category,
            boolean targetEnabled,
            long expectedVersion);

    /**
     * 查询目标业务系统的 6 类约束总开关与按维度过滤后的规则列表领域快照。
     *
     * @param systemCode      业务系统编码
     * @param dimensionFilter 可选的维度过滤字符串
     * @return 系统约束领域快照
     */
    DomainSystemConstraintsSnapshot loadSystemConstraintsSnapshot(String systemCode, String dimensionFilter);
}
