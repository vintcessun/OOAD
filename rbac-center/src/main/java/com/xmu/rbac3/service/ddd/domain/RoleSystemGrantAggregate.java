package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.shared.role.RbacDerivationAlgorithms.UiNodeSpec;
import com.xmu.rbac3.service.shared.role.RoleGrantVersionTagCalculator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * DDD 领域聚合根：角色在指定业务系统的直接 UI 授权聚合（{@code RoleSystemGrantAggregate}）。
 *
 * <p>GRASP：信息专家（Information Expert）。拥有当前直接 UI 集合、强版本标签、系统 UI 树结构与内置核心节点标记，
 * 直接承担 {@code If-Match} 并发防覆盖校验、禁止授予 {@code DIRECTORY} 目录节点与核心自举管理权限防误锁保护。
 */
public final class RoleSystemGrantAggregate {

    private final long roleId;
    private final String roleCode;
    private final boolean builtin;
    private final long systemId;
    private final String systemCode;
    private final Map<Long, UiNodeSpec> systemUiNodes;
    private Set<Long> directUiIds;

    /**
     * 重建角色在特定业务系统的直接 UI 授权聚合根。
     *
     * @param roleId             角色主键 ID
     * @param roleCode           角色唯一编码
     * @param builtin            是否为内置角色（如 {@code SUPER_ADMIN}）
     * @param systemId           业务系统主键 ID
     * @param systemCode         业务系统唯一编码
     * @param systemUiNodes      当前系统的 UI 权限树节点映射
     * @param currentDirectUiIds 当前已直接授予该角色的 UI 资源 ID 集合
     */
    public RoleSystemGrantAggregate(
            long roleId,
            String roleCode,
            boolean builtin,
            long systemId,
            String systemCode,
            Map<Long, UiNodeSpec> systemUiNodes,
            Set<Long> currentDirectUiIds) {
        this.roleId = roleId;
        this.roleCode = roleCode;
        this.builtin = builtin;
        this.systemId = systemId;
        this.systemCode = systemCode;
        this.systemUiNodes = Map.copyOf(systemUiNodes);
        this.directUiIds = new TreeSet<>(currentDirectUiIds);
    }

    /** 读取角色主键 ID（只读访问器）。 */
    public long roleId() {
        return roleId;
    }

    /** 读取角色唯一编码（只读访问器）。 */
    public String roleCode() {
        return roleCode;
    }

    /** 判断是否为内置角色（只读访问器）。 */
    public boolean builtin() {
        return builtin;
    }

    /** 读取目标业务系统主键 ID（只读访问器）。 */
    public long systemId() {
        return systemId;
    }

    /** 读取目标业务系统唯一编码（只读访问器）。 */
    public String systemCode() {
        return systemCode;
    }

    /** 返回当前聚合持有的直接 UI 资源 ID 不可变快照。 */
    public Set<Long> directUiIds() {
        return Set.copyOf(directUiIds);
    }

    /**
     * 基于当前直接授权集合计算确定性强版本指纹标签。
     *
     * @return 标准带双引号的强版本标签
     */
    public String strongEtag() {
        return RoleGrantVersionTagCalculator.computeStrongVersionTag(systemCode, roleId, directUiIds);
    }

    /**
     * 核验 {@code If-Match} 基线、节点归属与类型合法性及核心自举保护后，替换当前直接 UI 授权集合并返回新增授权差集。
     *
     * @param ifMatchEtag    客户端携带的强版本标签
     * @param requestedUiIds 请求替换后的目标直接 UI 资源 ID 集合
     * @return 相较替换前新增授予的 UI 资源 ID 集合
     */
    public Set<Long> replaceDirectGrants(String ifMatchEtag, Set<Long> requestedUiIds) {
        if (ifMatchEtag == null || ifMatchEtag.isBlank()) {
            throw new BusinessException(BusinessErrorCode.PRECONDITION_FAILED, "缺少 If-Match 请求头");
        }
        String expectedEtag = strongEtag();
        if (!Objects.equals(expectedEtag, ifMatchEtag.trim())) {
            throw new BusinessException(
                    BusinessErrorCode.PRECONDITION_FAILED,
                    "角色授权已被并发修改（ETag 不匹配），请刷新后重试",
                    Map.of("currentEtag", expectedEtag));
        }
        Set<Long> normalized = requestedUiIds == null ? Set.of() : new TreeSet<>(requestedUiIds);
        for (Long uiId : normalized) {
            UiNodeSpec node = systemUiNodes.get(uiId);
            if (node == null) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "包含非本系统的 UI 资源 ID: " + uiId);
            }
            if ("DIRECTORY".equals(node.type())) {
                throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "DIRECTORY 目录节点不可直接授予角色");
            }
        }
        if (builtin && "rbac-center".equals(systemCode)) {
            for (UiNodeSpec node : systemUiNodes.values()) {
                if (node.protectedCore() && !"DIRECTORY".equals(node.type()) && !normalized.contains(node.id())) {
                    throw new BusinessException(
                            BusinessErrorCode.PROTECTED_CORE_MODIFICATION_FORBIDDEN,
                            "禁止移除 SUPER_ADMIN 在权限中心的核心自举管理权限: " + node.code());
                }
            }
        }
        Set<Long> newlyAdded = new LinkedHashSet<>(normalized);
        newlyAdded.removeAll(directUiIds);
        this.directUiIds = normalized;
        return Set.copyOf(newlyAdded);
    }
}
