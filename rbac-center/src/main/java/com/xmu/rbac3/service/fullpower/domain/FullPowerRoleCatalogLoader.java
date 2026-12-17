package com.xmu.rbac3.service.fullpower.domain;

/**
 * FullPower 专属领域对象目录加载端口（尚无单个领域实例时，供 {@code FullPowerRoleCatalogService} 从持久化层还原满血对象）。
 */
public interface FullPowerRoleCatalogLoader {

    /**
     * 加载尚未附加协作者的全局满血角色继承图对象。
     *
     * @return 全局满血角色继承图实例
     */
    FullPowerRoleHierarchy loadHierarchy();

    /**
     * 加悲观行锁按角色主键加载尚未附加协作者的满血角色对象。
     *
     * @param roleId 角色主键 ID
     * @return 满血角色领域对象
     */
    FullPowerRole loadRoleForUpdate(long roleId);

    /**
     * 按目标业务系统的并发隔离策略（命中 {@code PERMISSION_ROLE_COUNT} 或触及超管角色时严格遵循 {@code L3 -> L2} 加锁顺序）
     * 加载尚未附加协作者的满血角色对象。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 目标业务系统编码
     * @return 已锁定满血角色领域对象
     */
    FullPowerRole loadRoleForSystemGrantUpdate(long roleId, String systemCode);

    /**
     * 按约束主键加载尚未附加协作者的满血约束规则对象。
     *
     * @param constraintId 约束规则主键 ID
     * @return 满血约束规则领域对象
     */
    FullPowerConstraintRule loadConstraint(long constraintId);
}
