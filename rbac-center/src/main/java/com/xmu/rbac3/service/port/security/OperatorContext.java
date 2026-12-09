package com.xmu.rbac3.service.port.security;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 已通过外层 Spring Security JWT 验签、撤销核验与行完整性核验的当前会话操作者上下文。
 *
 * <p>入口功能鉴权已在外层过滤链完成；本对象仅向业务/领域层提供对象级范围判断（根部门资格、部门子树路径、
 * 当前会话有效角色闭包及各系统授权委派上界）与同事务审计所需的不可变快照。
 */
public record OperatorContext(
        long userId,
        String subject,
        String username,
        String decryptedName,
        long departmentId,
        String departmentPath,
        long sessionId,
        String audienceSystemCode,
        long tokenVersion,
        long sessionVersion,
        boolean sessionConflict,
        Set<Long> activeDirectRoleIds,
        Set<Long> effectiveRoleIds,
        List<String> effectiveRoleCodes,
        Map<String, Set<Long>> ceilingEffectiveUiIdsBySystem
) {

    /**
     * 防御性复制当前操作者上下文中的全部角色集合与系统委派上界映射，确保上下文在请求全周期不可变。
     */
    public OperatorContext {
        activeDirectRoleIds = activeDirectRoleIds == null ? Set.of() : Set.copyOf(activeDirectRoleIds);
        effectiveRoleIds = effectiveRoleIds == null ? Set.of() : Set.copyOf(effectiveRoleIds);
        effectiveRoleCodes = effectiveRoleCodes == null ? List.of() : List.copyOf(effectiveRoleCodes);
        ceilingEffectiveUiIdsBySystem = ceilingEffectiveUiIdsBySystem == null
                ? Map.of()
                : Map.copyOf(ceilingEffectiveUiIdsBySystem);
    }

    /**
     * 责任：判断当前会话操作者是否归属全系统唯一根部门 {@code /1/}。
     *
     * <p>GRASP：信息专家（Information Expert）。本记录持有已验证的操作者部门物化路径，直接判定跨部门共享配置写资格。
     */
    public boolean isRootDepartmentMember() {
        return "/1/".equals(departmentPath);
    }

    /**
     * 责任：判断当前会话是否有效激活了内置超级管理员角色 {@code SUPER_ADMIN}。
     *
     * <p>GRASP：信息专家（Information Expert）。按当前会话已生效的角色闭包（而非未激活的其他直接角色）判定超管豁免资格，
     * 防止绕过 DSD 动态职责分离。
     */
    public boolean isEffectiveSuperAdmin() {
        return effectiveRoleCodes.contains("SUPER_ADMIN");
    }

    /**
     * 责任：判断目标部门路径是否位于当前操作者的管辖部门子树内。
     *
     * <p>GRASP：信息专家（Information Expert）。利用以 {@code /} 结尾的物化路径做精确前缀匹配，避免 {@code /1/2/} 误匹配 {@code /1/20/}。
     */
    public boolean managesDepartmentPath(String targetDepartmentPath) {
        return departmentPath != null
                && targetDepartmentPath != null
                && targetDepartmentPath.startsWith(departmentPath);
    }

    /**
     * 责任：返回当前会话在指定业务系统的有效 UI 节点授权委派上界集合。
     *
     * <p>GRASP：信息专家（Information Expert）。封装按系统隔离的当前会话上界读取，缺省返回空集实现默认拒绝。
     */
    public Set<Long> ceilingUiIdsForSystem(String systemCode) {
        return ceilingEffectiveUiIdsBySystem.getOrDefault(systemCode, Set.of());
    }
}
