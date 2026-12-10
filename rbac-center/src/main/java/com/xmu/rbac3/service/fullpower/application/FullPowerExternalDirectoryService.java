package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort.FullPowerDeptPage;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort.FullPowerDeptQuery;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort.FullPowerDeptUserPage;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort.FullPowerDeptUserQuery;
import com.xmu.rbac3.service.fullpower.domain.FullPowerDirectoryQueryPort.FullPowerUserProfile;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.List;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式三（{@code fullpower} 满血模型，Servlet MVC 平面）：外部组织部门目录与用户身份查询只读服务（零 {@code config} / 基础设施导入，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class FullPowerExternalDirectoryService implements ExternalDirectoryUseCase {

    private static final String CACHE_DEPT_PAGE = "rbac:dept-page";
    private static final String CACHE_DEPT_USERS = "rbac:dept-users";
    private static final String CACHE_USER_LOOKUP = "rbac:user-lookup";

    private final FullPowerDirectoryQueryPort directoryQueryPort;

    /**
     * 装配按消费者隔离的窄组织目录查询端口 {@link FullPowerDirectoryQueryPort}。
     *
     * <p>职责：只依赖本只读服务真实调用的 3 个目录查询方法，并在应用层完成领域快照与公共用例 DTO 的转换。
     * <p>GRASP：低耦合（Low Coupling）与保护变化（Protected Variations）。
     *
     * @param directoryQueryPort FullPower 窄组织目录查询端口
     */
    public FullPowerExternalDirectoryService(FullPowerDirectoryQueryPort directoryQueryPort) {
        this.directoryQueryPort = directoryQueryPort;
    }

    /**
     * 分页查询启用态组织部门列表并挂载 {@code Spring Cache} {@code rbac:dept-page}。
     *
     * <p>职责：校验分页参数，查询窄目录端口并映射为 {@link DepartmentPageResult}。
     * <p>GRASP：间接（Indirection）。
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
        FullPowerDeptPage page = directoryQueryPort.queryEnabledDepartments(
                new FullPowerDeptQuery(query.parentId(), query.keyword(), query.page(), query.pageSize()));
        List<DepartmentItemResult> items = page.items().stream()
                .map(d -> new DepartmentItemResult(d.id(), d.code(), d.name(), d.parentId(), d.hasChildren()))
                .toList();
        return new DepartmentPageResult(page.page(), page.pageSize(), page.total(), items);
    }

    /**
     * 分页查询指定启用部门下的活动用户列表并挂载 {@code Spring Cache} {@code rbac:dept-users}。
     *
     * <p>职责：校验分页参数，查询窄目录端口并映射为 {@link DepartmentUserPageResult}。
     * <p>GRASP：间接（Indirection）。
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
        FullPowerDeptUserPage page = directoryQueryPort.queryEnabledDepartmentUsers(
                new FullPowerDeptUserQuery(query.departmentId(), query.keyword(), query.page(), query.pageSize()));
        List<DepartmentUserItemResult> items = page.items().stream()
                .map(u -> new DepartmentUserItemResult(u.userId(), u.no(), u.name(), u.departmentId(), u.departmentName()))
                .toList();
        return new DepartmentUserPageResult(page.page(), page.pageSize(), page.total(), items);
    }

    /**
     * 按永久不可变 {@code subject} 解析活动用户的学工号与姓名并挂载 {@code Spring Cache} {@code rbac:user-lookup}。
     *
     * <p>职责：校验 {@code subject} 非空并委托目录端口查询档案。
     * <p>GRASP：间接（Indirection）。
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
        FullPowerUserProfile p = directoryQueryPort.lookupActiveUserBySubject(subject.trim());
        return new LookupUserResult(p.userId(), p.no(), p.name());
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
