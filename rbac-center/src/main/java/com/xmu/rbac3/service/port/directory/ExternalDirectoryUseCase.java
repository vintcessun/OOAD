package com.xmu.rbac3.service.port.directory;

import java.io.Serializable;
import java.util.List;

/**
 * 链路二核心入站用例契约：外部启用组织部门树懒加载、部门活动用户检索与按 {@code subject} 身份解析（{@code EXT-02}）。
 *
 * <p>结果记录实现 {@link Serializable} 亦可由 Jackson JSON 序列化进入 {@code Spring Cache} {@code RedisCacheManager}。
 */
public interface ExternalDirectoryUseCase {

    record DepartmentDirectoryQuery(Long parentId, String keyword, int page, int pageSize) {
    }

    record DepartmentItemResult(
            long id,
            String code,
            String name,
            Long parentId,
            boolean hasChildren
    ) implements Serializable {
    }

    record DepartmentPageResult(
            int page,
            int pageSize,
            long total,
            List<DepartmentItemResult> items
    ) implements Serializable {
    }

    record DepartmentUserQuery(long departmentId, String keyword, int page, int pageSize) {
    }

    record DepartmentUserItemResult(
            String userId,
            String no,
            String name,
            long departmentId,
            String departmentName
    ) implements Serializable {
    }

    record DepartmentUserPageResult(
            int page,
            int pageSize,
            long total,
            List<DepartmentUserItemResult> items
    ) implements Serializable {
    }

    /** 严格对齐 {@code course-project-mgt} {@code IdentityUserResponse(userId, no, name)}。 */
    record LookupUserResult(String userId, String no, String name) implements Serializable {
    }

    DepartmentPageResult listEnabledDepartments(DepartmentDirectoryQuery query);

    DepartmentUserPageResult listEnabledDepartmentUsers(DepartmentUserQuery query);

    LookupUserResult lookupUserBySubject(String subject);
}
