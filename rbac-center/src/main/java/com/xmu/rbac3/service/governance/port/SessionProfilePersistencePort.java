package com.xmu.rbac3.service.governance.port;

import com.xmu.rbac3.service.port.auth.IdentitySessionUseCase.SessionActiveRolesResult;
import com.xmu.rbac3.service.port.governance.SessionProfileUseCase.SessionUiNodeItem;
import com.xmu.rbac3.service.port.security.CachedSessionAuthzSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 当前管理端会话个人档案查询窄持久化端口（100% 纯 JDK 契约，零 JPA 实体与基础设施泄漏）。
 */
public interface SessionProfilePersistencePort {

    /**
     * 承载当前登录者已验签解密资料、会话版本、全局角色元数据与导航树节点的只读聚合快照。
     */
    record SessionProfileDataSnapshot(
            long userId,
            String subject,
            String username,
            String decryptedName,
            String decryptedNo,
            String maskedPhone,
            long departmentId,
            String departmentCode,
            String departmentName,
            String departmentPath,
            boolean mustChangePassword,
            long sessionId,
            long sessionVersion,
            SessionActiveRolesResult activeRolesView,
            Map<Long, RoleBrief> rolesById,
            Map<Long, Set<Long>> globalAdjacency,
            List<SessionUiNodeItem> centerUiTree
    ) {
    }

    /**
     * 纯领域角色简要元数据。
     */
    record RoleBrief(long id, String code, String name, String status) {
    }

    /**
     * 按当前已认证操作者与会话授权快照读取经行级 HMAC 验签与 AES 解密后的个人档案与中心界面树原始数据。
     *
     * <p>职责：收口 {@code sys_user}、{@code sys_department}、{@code sys_session}、{@code sys_role} 与 {@code sys_ui_resource} 的读取细节。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param userId             当前操作者用户 ID
     * @param sessionId          当前会话 ID
     * @param audienceSystemCode 受众系统编码
     * @param snapshot           当前会话一致性授权快照
     * @return 会话个人档案组装所需的数据快照
     */
    SessionProfileDataSnapshot loadVerifiedSessionProfileData(
            long userId,
            long sessionId,
            String audienceSystemCode,
            CachedSessionAuthzSnapshot snapshot);
}
