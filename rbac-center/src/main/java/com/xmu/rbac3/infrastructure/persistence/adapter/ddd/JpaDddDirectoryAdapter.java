package com.xmu.rbac3.infrastructure.persistence.adapter.ddd;

import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.ddd.domain.DddExternalDirectoryRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

/**
 * 范式二（{@code ddd}）专属的外部组织部门目录与活动用户身份查询窄只读仓储适配器（单一端口职责，由 {@code BackendParadigmCompositionConfig} 集中装配）。
 */
public class JpaDddDirectoryAdapter implements DddExternalDirectoryRepository {

    private final DepartmentJpaRepository departmentRepo;
    private final UserJpaRepository userRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;

    /**
     * 装配部门表、用户表仓储与行级 HMAC 验签及 PII 解密辅助组件。
     *
     * <p>职责：专职服务组织目录与用户档案只读查询，不注入任何会话写或登录锁定依赖。
     * <p>GRASP：高内聚（High Cohesion）与低耦合（Low Coupling）。
     *
     * @param departmentRepo 部门表仓储
     * @param userRepo       用户表仓储
     * @param hmacSupport    用户行 HMAC 验签与 AES-256-GCM 解密组件
     */
    public JpaDddDirectoryAdapter(
            DepartmentJpaRepository departmentRepo,
            UserJpaRepository userRepo,
            HmacIntegrityPersistenceSupport hmacSupport) {
        this.departmentRepo = departmentRepo;
        this.userRepo = userRepo;
        this.hmacSupport = hmacSupport;
    }

    /**
     * 分页查询启用态组织部门列表。
     *
     * @param query 部门目录分页与过滤参数
     * @return 启用部门领域分页快照
     */
    @Override
    public DomainDepartmentPage queryEnabledDepartments(DomainDepartmentQuery query) {
        PageRequest pageable = PageRequest.of(query.page() - 1, query.pageSize());
        String kw = query.keyword() == null ? "" : query.keyword().trim();
        Page<DepartmentEntity> pageData;
        if (!kw.isEmpty()) {
            pageData = departmentRepo.searchEnabledByKeyword(kw, pageable);
        } else if (query.parentId() == null) {
            pageData = departmentRepo.findEnabledRoots(pageable);
        } else {
            pageData = departmentRepo.findEnabledByParentId(query.parentId(), pageable);
        }
        List<DepartmentEntity> content = pageData.getContent();
        Set<Long> parentsWithChildren = content.isEmpty()
                ? Set.of()
                : new HashSet<>(departmentRepo.findParentIdsHavingEnabledChildren(
                        content.stream().map(DepartmentEntity::getId).toList()));
        List<DomainDepartmentItem> items = content.stream()
                .map(d -> new DomainDepartmentItem(
                        d.getId(), d.getCode(), d.getName(), d.getParentId(), parentsWithChildren.contains(d.getId())))
                .toList();
        return new DomainDepartmentPage(query.page(), query.pageSize(), pageData.getTotalElements(), items);
    }

    /**
     * 分页查询指定启用部门下的活动用户（逐行 HMAC 验签 + AES-256-GCM 解密）。
     *
     * @param query 部门用户分页与关键字过滤参数
     * @return 部门活动用户领域分页快照
     */
    @Override
    public DomainDepartmentUserPage queryEnabledDepartmentUsers(DomainDepartmentUserQuery query) {
        DepartmentEntity dept = departmentRepo.findById(query.departmentId())
                .filter(d -> "ENABLED".equals(d.getStatus()))
                .orElseThrow(() -> new BusinessException(
                        BusinessErrorCode.DEPARTMENT_NOT_FOUND, "启用部门不存在: " + query.departmentId()));
        String kw = query.keyword() == null ? "" : query.keyword().trim().toLowerCase(Locale.ROOT);
        List<DomainDepartmentUserItem> matched = new ArrayList<>();
        for (UserEntity u : userRepo.findByDepartmentIdAndStatusOrderByIdAsc(dept.getId(), "ACTIVE")) {
            hmacSupport.verifyUserIntegrity(u);
            String name = hmacSupport.decryptUserName(u);
            String safeNo = hmacSupport.decryptUserNumberOrUsername(u);
            if (kw.isEmpty()
                    || u.getSubject().toLowerCase(Locale.ROOT).contains(kw)
                    || safeNo.toLowerCase(Locale.ROOT).contains(kw)
                    || (name != null && name.toLowerCase(Locale.ROOT).contains(kw))) {
                matched.add(new DomainDepartmentUserItem(u.getSubject(), safeNo, name, dept.getId(), dept.getName()));
            }
        }
        int total = matched.size();
        int from = Math.min((query.page() - 1) * query.pageSize(), total);
        int to = Math.min(from + query.pageSize(), total);
        return new DomainDepartmentUserPage(query.page(), query.pageSize(), total, List.copyOf(matched.subList(from, to)));
    }

    /**
     * 按永久不可变 {@code subject} 查询活动用户的学工号与姓名（行级 HMAC 验签 + AES-256-GCM 解密）。
     *
     * @param subject 用户永久不可变主体标识
     * @return 用户基础档案快照
     */
    @Override
    public DomainUserProfile lookupActiveUserBySubject(String subject) {
        UserEntity user = userRepo.findBySubject(subject)
                .filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "有效用户不存在: " + subject));
        hmacSupport.verifyUserIntegrity(user);
        return new DomainUserProfile(
                user.getSubject(),
                hmacSupport.decryptUserNumberOrUsername(user),
                hmacSupport.decryptUserName(user));
    }
}
