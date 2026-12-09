package com.xmu.rbac3.service.port.directory;

import java.io.Serializable;
import java.util.List;

/**
 * 核心入站用例契约：外部启用组织部门树懒加载、部门活动用户检索与按永久 {@code subject} 身份解析（{@code EXT-02}）。
 */
public interface ExternalDirectoryUseCase {

    /**
     * 组织部门目录分页与关键字检索参数。
     */
    record DepartmentDirectoryQuery(Long parentId, String keyword, int page, int pageSize) {
    }

    /**
     * 单个启用态组织部门条目（{@code hasChildren} 仅统计启用态子部门）。
     */
    record DepartmentItemResult(
            long id,
            String code,
            String name,
            Long parentId,
            boolean hasChildren
    ) implements Serializable {
    }

    /**
     * 启用态组织部门分页结果。
     */
    record DepartmentPageResult(
            int page,
            int pageSize,
            long total,
            List<DepartmentItemResult> items
    ) implements Serializable {
    }

    /**
     * 指定部门下活动用户分页与关键字检索参数。
     */
    record DepartmentUserQuery(long departmentId, String keyword, int page, int pageSize) {
    }

    /**
     * 部门活动用户单条脱敏展示档案。
     */
    record DepartmentUserItemResult(
            String userId,
            String no,
            String name,
            long departmentId,
            String departmentName
    ) implements Serializable {
    }

    /**
     * 部门活动用户分页结果。
     */
    record DepartmentUserPageResult(
            int page,
            int pageSize,
            long total,
            List<DepartmentUserItemResult> items
    ) implements Serializable {
    }

    /**
     * 按主体标识解析的用户基础档案（对齐上游 {@code IdentityUserResponse(userId, no, name)}）。
     */
    record LookupUserResult(String userId, String no, String name) implements Serializable {
    }

    /**
     * 分页查询 {@code ENABLED} 启用态组织部门列表（未指定 {@code parentId} 且无关键字时返回根部门列表）。
     *
     * <p>前置条件：{@code page >= 1} 且 {@code 1 <= pageSize <= 100}（越界返回 400 {@code INVALID_ARGUMENT}）。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门分页结果
     */
    DepartmentPageResult listEnabledDepartments(DepartmentDirectoryQuery query);

    /**
     * 分页查询指定 {@code ENABLED} 启用部门下的 {@code ACTIVE} 活动用户，逐行验签 {@code sys_user.integrity_mac} 并解密工号与姓名。
     *
     * <p>前置条件：分页参数合法且目标部门存在并处于启用态（已停用或不存在的部门返回 404 {@code DEPARTMENT_NOT_FOUND}）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户分页结果
     */
    DepartmentUserPageResult listEnabledDepartmentUsers(DepartmentUserQuery query);

    /**
     * 按永久不可变 {@code subject} 解析 {@code ACTIVE} 活动用户的学工号与真实姓名（强制行级 HMAC 验签）。
     *
     * <p>前置条件：{@code subject} 非空白（否则返回 400），目标用户存在且为 {@code ACTIVE}（否则返回 404 {@code USER_NOT_FOUND}）。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名解析结果
     */
    LookupUserResult lookupUserBySubject(String subject);
}
