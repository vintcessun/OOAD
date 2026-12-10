package com.xmu.rbac3.service.ddd.domain;

import java.util.List;

/**
 * DDD 专属外部组织部门目录与用户身份查询只读领域端口（按消费者隔离，零 {@code *UseCase} 应用层 DTO 依赖）。
 */
public interface DddExternalDirectoryRepository {

    /** DDD 领域部门目录查询参数。 */
    record DomainDepartmentQuery(Long parentId, String keyword, int page, int pageSize) {
    }

    /** DDD 领域启用部门条目。 */
    record DomainDepartmentItem(long id, String code, String name, Long parentId, boolean hasChildren) {
    }

    /** DDD 领域启用部门分页快照。 */
    record DomainDepartmentPage(int page, int pageSize, long total, List<DomainDepartmentItem> items) {
    }

    /** DDD 领域部门用户查询参数。 */
    record DomainDepartmentUserQuery(long departmentId, String keyword, int page, int pageSize) {
    }

    /** DDD 领域部门活动用户条目。 */
    record DomainDepartmentUserItem(String userId, String no, String name, long departmentId, String departmentName) {
    }

    /** DDD 领域部门活动用户分页快照。 */
    record DomainDepartmentUserPage(int page, int pageSize, long total, List<DomainDepartmentUserItem> items) {
    }

    /** DDD 领域活动用户基础档案。 */
    record DomainUserProfile(String userId, String no, String name) {
    }

    /**
     * 分页查询启用态组织部门列表。
     *
     * @param query 部门目录查询参数
     * @return 启用部门分页快照
     */
    DomainDepartmentPage queryEnabledDepartments(DomainDepartmentQuery query);

    /**
     * 分页查询指定启用部门下的活动用户（含行级 HMAC 验签与 AES-256-GCM 解密）。
     *
     * @param query 部门用户查询参数
     * @return 部门活动用户分页快照
     */
    DomainDepartmentUserPage queryEnabledDepartmentUsers(DomainDepartmentUserQuery query);

    /**
     * 按永久不可变 {@code subject} 解析活动用户的学工号与姓名。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名档案
     */
    DomainUserProfile lookupActiveUserBySubject(String subject);
}
