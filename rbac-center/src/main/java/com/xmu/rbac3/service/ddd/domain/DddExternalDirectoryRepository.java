package com.xmu.rbac3.service.ddd.domain;

import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentDirectoryQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserPageResult;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.DepartmentUserQuery;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase.LookupUserResult;

/**
 * DDD 专属外部组织部门目录与用户身份查询只读领域端口（按消费者隔离，不含任何账号认证或会话写方法）。
 */
public interface DddExternalDirectoryRepository {

    /**
     * 分页查询启用态组织部门列表。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门分页结果
     */
    DepartmentPageResult queryEnabledDepartments(DepartmentDirectoryQuery query);

    /**
     * 分页查询指定启用部门下的活动用户（含行级 HMAC 验签与 AES-256-GCM 解密）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户分页结果
     */
    DepartmentUserPageResult queryEnabledDepartmentUsers(DepartmentUserQuery query);

    /**
     * 按永久不可变 {@code subject} 解析活动用户的学工号与姓名。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名解析结果
     */
    LookupUserResult lookupActiveUserBySubject(String subject);
}
