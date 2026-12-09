package com.xmu.rbac3.service.ddd.application;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式二（{@code ddd} 领域驱动设计）：外部组织部门目录与用户身份查询应用服务。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "ddd")
public class DddExternalDirectoryService implements ExternalDirectoryUseCase {

    private final DddExternalDirectoryRepository directoryRepository;

    /**
     * 装配按职责隔离的 DDD 只读外部组织目录领域端口。
     *
     * <p>职责：仅依赖只读目录查询端口 {@link DddExternalDirectoryRepository}，完全隔离账号认证与会话修改职责。
     * <p>GRASP：低耦合（Low Coupling）。践行接口隔离原则，只依赖本消费者实际使用的 3 个目录查询方法。
     *
     * @param directoryRepository DDD 外部组织目录只读端口
     */
    public DddExternalDirectoryService(DddExternalDirectoryRepository directoryRepository) {
        this.directoryRepository = directoryRepository;
    }

    /**
     * 查询启用态组织部门分页并挂载 {@code Spring Cache} {@code rbac:dept-page}。
     *
     * <p>职责：执行零 I/O 分页边界快检后委托领域端口查询。
     * <p>GRASP：保护变化（Protected Variations）。在应用服务边界声明式管理缓存与只读事务。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门分页结果
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_PAGE,
            key = "(#query.parentId() == null ? 'root' : #query.parentId()) + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
    public DepartmentPageResult listEnabledDepartments(DepartmentDirectoryQuery query) {
        validatePaging(query.page(), query.pageSize());
        return directoryRepository.queryEnabledDepartments(query);
    }

    /**
     * 查询指定启用部门下的活动用户分页并挂载 {@code Spring Cache} {@code rbac:dept-users}。
     *
     * <p>职责：入口完成零 I/O 分页快检后委托只读目录端口返回已验签解密的部门人员列表。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户分页结果
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_USERS,
            key = "#query.departmentId() + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
    public DepartmentUserPageResult listEnabledDepartmentUsers(DepartmentUserQuery query) {
        validatePaging(query.page(), query.pageSize());
        return directoryRepository.queryEnabledDepartmentUsers(query);
    }

    /**
     * 按永久不可变 {@code subject} 解析有效用户基础档案并挂载 {@code Spring Cache} {@code rbac:user-lookup}。
     *
     * <p>职责：拒绝空白 {@code subject}，委托目录端口读取验签解密后的工号与姓名。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户工号与姓名解析结果
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = ServletJpaAndSpringCacheConfig.CACHE_USER_LOOKUP, key = "#subject")
    public LookupUserResult lookupUserBySubject(String subject) {
        if (subject == null || subject.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId(subject) 不能为空");
        }
        return directoryRepository.lookupActiveUserBySubject(subject.trim());
    }

    /**
     * 校验分页参数满足 {@code page >= 1} 且 {@code 1 <= pageSize <= 100}。
     *
     * @param page     1 基页码
     * @param pageSize 每页条数上限
     */
    private static void validatePaging(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界：须满足 page >= 1 且 1 <= pageSize <= 100");
        }
    }
}
