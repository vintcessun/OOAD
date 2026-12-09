package com.xmu.rbac3.service.port.role;

import java.io.Serializable;
import java.util.List;
import java.util.Set;

/**
 * 链路一核心入站用例契约：全局跨系统角色继承 DAG 与多系统 UI 菜单/按钮直接赋权（{@code ROLE-02}、{@code ROLE-03}）。
 *
 * <p>严格遵守审查红线 1：加边与删边拆分为两个独立公开业务方法，严禁 {@code boolean add} 控制耦合。
 */
public interface RoleHierarchyGrantUseCase {

    record RoleNodeItem(
            long id,
            String code,
            String name,
            String description,
            String status,
            boolean builtin,
            long closureVersion,
            long version
    ) implements Serializable {
    }

    record HierarchyEdgeItem(long seniorRoleId, long juniorRoleId, boolean effective) implements Serializable {
    }

    record GlobalRoleHierarchyResult(List<RoleNodeItem> roles, List<HierarchyEdgeItem> edges) {
    }

    record AddRoleInheritanceCommand(long seniorRoleId, long juniorRoleId) {
    }

    record RemoveRoleInheritanceCommand(long seniorRoleId, long juniorRoleId) {
    }

    record UiGrantNodeView(
            long id,
            Long parentId,
            String type,
            String code,
            String labelZh,
            String status,
            boolean protectedCore,
            boolean directlyGranted,
            boolean effectivelyGranted,
            List<List<String>> provenanceRolePaths
    ) {
    }

    record RoleSystemGrantViewResult(
            long roleId,
            String roleCode,
            String roleName,
            String systemCode,
            String strongEtag,
            Set<Long> directUiResourceIds,
            Set<Long> effectiveUiResourceIds,
            Set<String> derivedApiOperationIds,
            List<UiGrantNodeView> uiTreeNodes
    ) {
    }

    record ReplaceRoleUiGrantsCommand(
            long roleId,
            String systemCode,
            String ifMatchEtag,
            Set<Long> uiResourceIds
    ) {
    }

    GlobalRoleHierarchyResult getGlobalRoleHierarchy();

    void addRoleInheritance(AddRoleInheritanceCommand command);

    void removeRoleInheritance(RemoveRoleInheritanceCommand command);

    RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode);

    RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command);
}
