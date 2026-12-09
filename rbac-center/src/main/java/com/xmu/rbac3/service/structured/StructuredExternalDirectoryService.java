package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.SharedRbacPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.service.port.directory.ExternalDirectoryUseCase;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 范式一（{@code structured} 事务脚本风格）：链路二外部组织部门树与用户身份解析（{@code EXT-02}，挂载 {@code Spring Cache} {@code RedisCacheManager}）。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
public class StructuredExternalDirectoryService implements ExternalDirectoryUseCase {

    private final SharedRbacPersistenceSupport support;

    /**
     * 责任：注入共享持久化与密码学底座。
     *
     * <p>GRASP：信息专家（Information Expert）。直接组织启用部门分页、行级 HMAC 验签与 AES-256-GCM 解密查询。
     */
    public StructuredExternalDirectoryService(SharedRbacPersistenceSupport support) {
        this.support = support;
    }

    /**
     * 责任：逐层分页查询 {@code ENABLED} 组织部门目录，未传 {@code parentId} 且无 {@code keyword} 时返回根部门，并通过 {@code Spring Cache} 缓存。
     *
     * <p>GRASP：信息专家与保护变化（Information Expert &amp; Protected Variations）。{@code hasChildren} 仅统计 {@code ENABLED} 子部门，避免暴露已停用节点。
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_PAGE,
            key = "(#query.parentId() == null ? 'root' : #query.parentId()) + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
    public DepartmentPageResult listEnabledDepartments(DepartmentDirectoryQuery query) {
        validatePaging(query.page(), query.pageSize());
        PageRequest pageable = PageRequest.of(query.page() - 1, query.pageSize());
        String kw = query.keyword() == null ? "" : query.keyword().trim();

        Page<DepartmentEntity> pageData;
        if (!kw.isEmpty()) {
            pageData = support.departmentRepo().searchEnabledByKeyword(kw, pageable);
        } else if (query.parentId() == null) {
            pageData = support.departmentRepo().findEnabledRoots(pageable);
        } else {
            pageData = support.departmentRepo().findEnabledByParentId(query.parentId(), pageable);
        }

        List<DepartmentEntity> content = pageData.getContent();
        Set<Long> parentsWithChildren = content.isEmpty()
                ? Set.of()
                : new HashSet<>(support.departmentRepo().findParentIdsHavingEnabledChildren(
                        content.stream().map(DepartmentEntity::getId).toList()));

        List<DepartmentItemResult> items = content.stream()
                .map(d -> new DepartmentItemResult(
                        d.getId(),
                        d.getCode(),
                        d.getName(),
                        d.getParentId(),
                        parentsWithChildren.contains(d.getId())))
                .toList();
        return new DepartmentPageResult(query.page(), query.pageSize(), pageData.getTotalElements(), items);
    }

    /**
     * 责任：分页查询指定 {@code ENABLED} 部门下的 {@code ACTIVE} 用户，逐行验签 {@code sys_user.integrity_mac} 并用 {@code AES-256-GCM} 解密工号/姓名。
     *
     * <p>GRASP：信息专家（Information Expert）。停用部门一律返回 {@code 404}，确保下游选人组件不选入归档部门人员。
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(
            cacheNames = ServletJpaAndSpringCacheConfig.CACHE_DEPT_USERS,
            key = "#query.departmentId() + ':' + (#query.keyword() == null ? '' : #query.keyword().trim()) + ':' + #query.page() + ':' + #query.pageSize()")
    public DepartmentUserPageResult listEnabledDepartmentUsers(DepartmentUserQuery query) {
        validatePaging(query.page(), query.pageSize());
        DepartmentEntity dept = support.departmentRepo().findById(query.departmentId())
                .filter(d -> "ENABLED".equals(d.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "启用部门不存在: " + query.departmentId()));

        String kw = query.keyword() == null ? "" : query.keyword().trim().toLowerCase(Locale.ROOT);
        List<UserEntity> activeUsers = support.userRepo().findByDepartmentIdAndStatusOrderByIdAsc(dept.getId(), "ACTIVE");
        List<DepartmentUserItemResult> matched = new ArrayList<>();
        for (UserEntity u : activeUsers) {
            support.verifyUserIntegrity(u);
            String name = support.fieldEncryptionPort().decryptUserPii(
                    u.getSubject(), "name", u.getNameCiphertext(), u.getNameNonce(), u.getPiiKeyVersion());
            String no = support.fieldEncryptionPort().decryptUserPii(
                    u.getSubject(), "no", u.getNoCiphertext(), u.getNoNonce(), u.getPiiKeyVersion());
            String safeNo = no == null ? u.getUsername() : no;
            if (kw.isEmpty()
                    || u.getSubject().toLowerCase(Locale.ROOT).contains(kw)
                    || safeNo.toLowerCase(Locale.ROOT).contains(kw)
                    || (name != null && name.toLowerCase(Locale.ROOT).contains(kw))) {
                matched.add(new DepartmentUserItemResult(u.getSubject(), safeNo, name, dept.getId(), dept.getName()));
            }
        }
        int total = matched.size();
        int fromIndex = Math.min((query.page() - 1) * query.pageSize(), total);
        int toIndex = Math.min(fromIndex + query.pageSize(), total);
        return new DepartmentUserPageResult(
                query.page(),
                query.pageSize(),
                total,
                List.copyOf(matched.subList(fromIndex, toIndex)));
    }

    /**
     * 责任：按永久不可变 {@code subject} 查询 {@code ACTIVE} 用户工号与姓名（{@code Spring Cache} {@code rbac:user-lookup} 缓存，行级 HMAC 必验）。
     *
     * <p>GRASP：信息专家（Information Expert）。严格对齐 {@code course-project-mgt} {@code IdentityUserResponse(userId, no, name)}。
     */
    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = ServletJpaAndSpringCacheConfig.CACHE_USER_LOOKUP, key = "#subject")
    public LookupUserResult lookupUserBySubject(String subject) {
        if (subject == null || subject.isBlank()) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "userId(subject) 不能为空");
        }
        UserEntity user = support.userRepo().findBySubject(subject.trim())
                .filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "有效用户不存在: " + subject));
        support.verifyUserIntegrity(user);
        String name = support.fieldEncryptionPort().decryptUserPii(
                user.getSubject(), "name", user.getNameCiphertext(), user.getNameNonce(), user.getPiiKeyVersion());
        String no = support.fieldEncryptionPort().decryptUserPii(
                user.getSubject(), "no", user.getNoCiphertext(), user.getNoNonce(), user.getPiiKeyVersion());
        return new LookupUserResult(user.getSubject(), no == null ? user.getUsername() : no, name);
    }

    public static void validatePaging(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界：须满足 page >= 1 且 1 <= pageSize <= 100");
        }
    }
}
