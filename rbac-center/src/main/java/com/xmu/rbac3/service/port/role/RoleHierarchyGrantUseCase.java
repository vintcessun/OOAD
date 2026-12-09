package com.xmu.rbac3.service.port.role;

import java.io.Serializable;
import java.util.List;
import java.util.Set;

/**
 * 核心入站用例契约：全局跨系统角色继承有向无环图（DAG）与多系统 UI 菜单/按钮直接赋权（{@code ROLE-02}、{@code ROLE-03}）。
 *
 * <p>严格遵守审查红线 1 与里氏替换原则（LSP）：
 * <ul>
 *   <li>加边与删边拆分为语义单一的独立公开业务方法，零 {@code boolean} 控制耦合；</li>
 *   <li>{@code structured}、{@code ddd}、{@code fullpower} 三套实现共享同一前置条件、副作用承诺与错误码语义。</li>
 * </ul>
 */
public interface RoleHierarchyGrantUseCase {

    /**
     * 全局角色节点只读数据项。
     */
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

    /**
     * 全局角色继承有向边（{@code seniorRoleId -> juniorRoleId}）只读数据项。
     */
    record HierarchyEdgeItem(long seniorRoleId, long juniorRoleId, boolean effective) implements Serializable {
    }

    /**
     * 全局角色继承 DAG 节点与有向边查询结果。
     */
    record GlobalRoleHierarchyResult(List<RoleNodeItem> roles, List<HierarchyEdgeItem> edges) {
    }

    /**
     * 添加角色继承边命令（上级角色继承下级角色的有效权限）。
     */
    record AddRoleInheritanceCommand(long seniorRoleId, long juniorRoleId) {
    }

    /**
     * 移除角色继承边命令。
     */
    record RemoveRoleInheritanceCommand(long seniorRoleId, long juniorRoleId) {
    }

    /**
     * 单个 UI 权限树节点的直接赋权、有效生效与多路径继承溯源视图。
     */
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

    /**
     * 角色在指定业务系统的完整赋权、有效 UI 展开、自动推导 API 与强 {@code ETag} 视图结果。
     */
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

    /**
     * 整组替换角色在指定业务系统的直接 UI 资源授权命令。
     */
    record ReplaceRoleUiGrantsCommand(
            long roleId,
            String systemCode,
            String ifMatchEtag,
            Set<Long> uiResourceIds
    ) {
    }

    /**
     * 查询全局角色节点列表与全部有向继承边，并标记受停用节点影响是否仍有效传导。
     *
     * <p>职责：返回与具体业务系统解耦的全局角色继承 DAG 拓扑只读视图（无任何写副作用）。
     *
     * @return 全局角色节点列表与有向继承边列表
     */
    GlobalRoleHierarchyResult getGlobalRoleHierarchy();

    /**
     * 在全局角色继承 DAG 中添加一条 {@code seniorRoleId -> juniorRoleId} 有向继承边。
     *
     * <p>前置条件：操作者必须归属根部门（{@code /1/}）；若任一端为内置角色则操作者须为有效 {@code SUPER_ADMIN}；
     * 上下级不可相同、不可重复、不可成环，且加边带来的跨系统新增有效 UI 不得超出当前会话授权委派上界、不得违反静态约束。
     * <p>副作用与失败语义：同事务写入继承边、仅递增上级及全部祖先角色的 {@code closure_version} 并写入本地成功审计；
     * 失败时抛出 {@code ROLE_CYCLE}（409）、{@code ROLE_EDGE_EXISTS}（409）、{@code PRIVILEGE_CEILING_EXCEEDED}（403）、
     * {@code CONSTRAINT_VIOLATION}（409）或 {@code ROLE_NOT_FOUND}（404）并整事务回滚。
     *
     * @param command 添加角色继承边命令
     */
    void addRoleInheritance(AddRoleInheritanceCommand command);

    /**
     * 从全局角色继承 DAG 中移除已存在的 {@code seniorRoleId -> juniorRoleId} 有向继承边。
     *
     * <p>前置条件：操作者归属根部门（触及内置角色需有效 {@code SUPER_ADMIN}），目标继承边真实存在，
     * 移除后不违反静态共现或角色持有人数下限约束，且至少保留一名可正常激活登录的根部门 {@code SUPER_ADMIN}。
     * <p>副作用与失败语义：同事务删除继承边、递增删边前上级及原祖先角色的 {@code closure_version} 并写入本地成功审计；
     * 失败时抛出 {@code ROLE_EDGE_NOT_FOUND}（404）、{@code CONSTRAINT_VIOLATION}（409）或 {@code LAST_SUPER_ADMIN}（409）。
     *
     * @param command 移除角色继承边命令
     */
    void removeRoleInheritance(RemoveRoleInheritanceCommand command);

    /**
     * 查询指定角色在目标业务系统的直接 UI 授权、经启用继承闭包展开的有效 UI、经 {@code UI <-> API} 推导的 API 操作、多路径溯源与强 {@code ETag}。
     *
     * <p>前置条件：目标 {@code roleId} 与 {@code systemCode} 均已存在（否则抛出 404）。
     *
     * @param roleId     角色主键 ID
     * @param systemCode 业务系统唯一编码
     * @return 角色在指定业务系统的完整赋权与溯源视图
     */
    RoleSystemGrantViewResult getRoleSystemGrants(long roleId, String systemCode);

    /**
     * 携带强 {@code If-Match} 整组替换指定角色在目标业务系统的直接 {@code MENU}/{@code BUTTON} 授权集合。
     *
     * <p>前置条件：操作者归属根部门；{@code ifMatchEtag} 必须非空且与当前直接授权强 {@code ETag} 完全一致（失配返回 412）；
     * 请求集合仅含本系统非 {@code DIRECTORY} 节点；不可剥夺内置超管核心自举权限；新增权限不超当前会话委派上界；不违反六类约束且保留可操作超管。
     * <p>副作用与失败语义：重算关系行 HMAC-SHA256 签名替换保存授权关系、增量递增该角色及祖先角色的 {@code closure_version} 并写入同事务审计；
     * 失败时抛出 {@code PRECONDITION_FAILED}（412）、{@code INVALID_ARGUMENT}（400）、{@code PROTECTED_CORE_MODIFICATION_FORBIDDEN}（403）、
     * {@code PRIVILEGE_CEILING_EXCEEDED}（403）、{@code ROLE_PERMISSION_CONSTRAINT_VIOLATION}（409）或 {@code LAST_SUPER_ADMIN}（409）。
     *
     * @param command 整组替换角色系统直接 UI 授权命令
     * @return 更新后的最新赋权视图与新强 {@code ETag}
     */
    RoleSystemGrantViewResult replaceRoleSystemGrants(ReplaceRoleUiGrantsCommand command);
}
