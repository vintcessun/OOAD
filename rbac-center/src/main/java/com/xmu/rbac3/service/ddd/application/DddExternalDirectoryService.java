package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository.DomainDepartmentPage;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository.DomainDepartmentQuery;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository.DomainDepartmentUserPage;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository.DomainDepartmentUserQuery;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository.DomainUserProfile;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：外部组织部门目录与用户身份查询应用服务（负责应用层入参/结果与领域分页模型的边界转换，零配置与基础设施耦合）。
 */
public class DddExternalDirectoryService implements ExternalDirectoryUseCase {

    private static final String CACHE_DEPT_PAGE = "rbac:dept-page";
    private static final String CACHE_DEPT_USERS = "rbac:dept-users";
    private static final String CACHE_USER_LOOKUP = "rbac:user-lookup";

    private final DddExternalDirectoryRepository directoryRepository;

    /**
     * 装配按职责隔离的 DDD 只读外部组织目录领域端口。
     *
     * @param directoryRepository DDD 外部组织目录只读端口
     */
    public DddExternalDirectoryService(DddExternalDirectoryRepository directoryRepository) {
        this.directoryRepository = directoryRepository;
    }

    /**
     * 查询启用态组织部门分页并转换领域分页模型为公共用例结果。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门分页结果
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = CACHE_DEPT_PAGE,
            key = "(#query.parentId() == null ? 'root' : #query.parentId()) + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
    public DepartmentPageResult listEnabledDepartments(DepartmentDirectoryQuery query) {
        validatePaging(query.page(), query.pageSize());
        DomainDepartmentPage page = directoryRepository.queryEnabledDepartments(
                new DomainDepartmentQuery(query.parentId(), query.keyword(), query.page(), query.pageSize()));
        return new DepartmentPageResult(
                page.page(),
                page.pageSize(),
                page.total(),
                page.items().stream()
                        .map(d -> new DepartmentItemResult(d.id(), d.code(), d.name(), d.parentId(), d.hasChildren()))
                        .toList());
    }

    /**
     * 查询指定启用部门下的活动用户分页并转换领域分页模型为公共用例结果。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户分页结果
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = CACHE_DEPT_USERS,
            key = "#query.departmentId() + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
    public DepartmentUserPageResult listEnabledDepartmentUsers(DepartmentUserQuery query) {
        validatePaging(query.page(), query.pageSize());
        DomainDepartmentUserPage page = directoryRepository.queryEnabledDepartmentUsers(
                new DomainDepartmentUserQuery(query.departmentId(), query.keyword(), query.page(), query.pageSize()));
        return new DepartmentUserPageResult(
                page.page(),
                page.pageSize(),
                page.total(),
                page.items().stream()
                        .map(u -> new DepartmentUserItemResult(u.userId(), u.no(), u.name(), u.departmentId(), u.departmentName()))
                        .toList());
    }

    /**
     * 按永久不可变 {@code subject} 解析有效用户基础档案。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名解析结果
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CACHE_USER_LOOKUP, key = "#subject")
    public LookupUserResult lookupUserBySubject(String subject) {
        if (subject == null || subject.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId(subject) 不能为空");
        }
        DomainUserProfile p = directoryRepository.lookupActiveUserBySubject(subject.trim());
        return new LookupUserResult(p.userId(), p.no(), p.name());
    }

    /** 校验分页参数满足 {@code page >= 1} 且 {@code 1 <= pageSize <= 100}。 */
    private static void validatePaging(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界：须满足 page >= 1 且 1 <= pageSize <= 100");
        }
    }
}
