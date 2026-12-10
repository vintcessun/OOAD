package com.xmu.rbac3.service.fullpower.domain;

import java.util.List;

/**
 * FullPower 专属外部组织部门目录与用户身份查询窄只读端口（按消费者隔离，零 {@code *UseCase} 应用层 DTO 依赖）。
 */
public interface FullPowerDirectoryQueryPort {

    /** FullPower 领域部门目录查询参数。 */
    record FullPowerDeptQuery(Long parentId, String keyword, int page, int pageSize) {
    }

    /** FullPower 领域启用部门条目。 */
    record FullPowerDeptItem(long id, String code, String name, Long parentId, boolean hasChildren) {
    }

    /** FullPower 领域启用部门分页快照。 */
    record FullPowerDeptPage(int page, int pageSize, long total, List<FullPowerDeptItem> items) {
    }

    /** FullPower 领域部门用户查询参数。 */
    record FullPowerDeptUserQuery(long departmentId, String keyword, int page, int pageSize) {
    }

    /** FullPower 领域部门活动用户条目。 */
    record FullPowerDeptUserItem(String userId, String no, String name, long departmentId, String departmentName) {
    }

    /** FullPower 领域部门活动用户分页快照。 */
    record FullPowerDeptUserPage(int page, int pageSize, long total, List<FullPowerDeptUserItem> items) {
    }

    /** FullPower 领域活动用户基础档案。 */
    record FullPowerUserProfile(String userId, String no, String name) {
    }

    /**
     * 分页查询启用态组织部门目录。
     *
     * @param query 部门目录查询参数
     * @return 启用部门分页快照
     */
    FullPowerDeptPage queryEnabledDepartments(FullPowerDeptQuery query);

    /**
     * 分页查询指定启用部门下的活动用户（含行级 HMAC 验签与 AES-256-GCM 解密）。
     *
     * @param query 部门用户查询参数
     * @return 部门活动用户分页快照
     */
    FullPowerDeptUserPage queryEnabledDepartmentUsers(FullPowerDeptUserQuery query);

    /**
     * 按永久不可变 {@code subject} 解析有效用户的学工号与姓名。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名档案
     */
    FullPowerUserProfile lookupActiveUserBySubject(String subject);
}
