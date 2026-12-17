package com.xmu.rbac3.service.port.governance;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.ActivatableRoleItem;
import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.DynamicConstraintHint;
import java.util.List;

/**
 * 权限中心管理端当前会话个人档案与界面导航权限快照入站用例契约。
 *
 * <p>严格遵循接口隔离原则（ISP）与审查红线 6：仅暴露管理端外壳渲染当前登录者档案、动态冲突提示及导航菜单所需的单一契约，
 * 与系统资源、部门用户、角色约束等低频治理写接口彻底解耦。
 */
public interface SessionProfileUseCase {

    /**
     * 经继承获得的只读角色视图（标明由哪些已激活直接角色继承而来）。
     */
    record InheritedRoleItem(
            long id,
            String code,
            String name,
            List<String> sourceDirectRoleCodes
    ) {
    }

    /**
     * 权限中心界面资源导航节点视图。
     */
    record SessionUiNodeItem(
            long id,
            Long parentId,
            String type,
            String code,
            String labelZh,
            String frontendPath,
            String status,
            boolean effective
    ) {
    }

    /**
     * 当前已认证管理端会话的完整个人档案、角色状态与界面导航权限快照。
     */
    record CurrentSessionProfileResult(
            long userId,
            String subject,
            String username,
            String name,
            String no,
            String maskedPhone,
            long departmentId,
            String departmentCode,
            String departmentName,
            String departmentPath,
            boolean mustChangePassword,
            String systemCode,
            long sessionId,
            long sessionVersion,
            boolean conflict,
            List<String> conflictReasons,
            List<ActivatableRoleItem> activatableRoles,
            List<Long> activeRoleIds,
            List<InheritedRoleItem> inheritedRoles,
            List<String> effectiveRoleCodes,
            List<DynamicConstraintHint> dynamicConstraints,
            List<String> effectiveUiCodes,
            List<String> effectiveApiOperationIds,
            List<SessionUiNodeItem> centerUiTree
    ) {
    }

    /**
     * 读取当前已登录管理端用户的会话个人档案、可激活直接角色、继承只读角色与导航树快照。
     *
     * <p>职责：为管理控制台外壳与个人页一次性组装已验签个人档案与有效菜单导航快照。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 当前会话个人档案与导航树结果
     */
    CurrentSessionProfileResult getCurrentSessionProfile();
}
