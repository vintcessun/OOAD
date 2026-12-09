package com.xmu.rbac3.service.structured;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.persistence.adapter.shared.HmacIntegrityPersistenceSupport;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.DepartmentJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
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
 * 范式一（{@code structured} 事务脚本风格）：外部组织部门树与用户身份解析服务（{@code EXT-02}，挂载 {@code Spring Cache} {@code RedisCacheManager}）。
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "structured")
public class StructuredExternalDirectoryService implements ExternalDirectoryUseCase {

    private final DepartmentJpaRepository departmentRepo;
    private final UserJpaRepository userRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;

    /**
     * 装配组织目录查询所需的部门仓储、用户仓储与行级 HMAC 验签解密组件。
     *
     * <p>职责：仅依赖本只读目录服务实际访问的 2 个 JPA 仓储与密码学验签组件，杜绝依赖无关的写表仓储。
     * <p>GRASP：信息专家（Information Expert）与低耦合（Low Coupling）。直接基于部门与用户表组织启用节点过滤、行级验签与 AES-256-GCM 解密。
     *
     * @param departmentRepo 部门表 JPA 仓储
     * @param userRepo       用户表 JPA 仓储
     * @param hmacSupport    用户行 HMAC 验签与 PII 解密组件
     */
    public StructuredExternalDirectoryService(
            DepartmentJpaRepository departmentRepo,
            UserJpaRepository userRepo,
            HmacIntegrityPersistenceSupport hmacSupport) {
        this.departmentRepo = departmentRepo;
        this.userRepo = userRepo;
        this.hmacSupport = hmacSupport;
    }

    /**
     * 逐层分页查询 {@code ENABLED} 启用态组织部门目录（未传 {@code parentId} 且无关键字时返回根部门），并通过 {@code Spring Cache} 缓存。
     *
     * <p>职责：校验分页边界，执行关键字搜索或父子层级查询，并仅统计启用态子部门计算 {@code hasChildren} 标记。
     * <p>GRASP：信息专家（Information Expert）与保护变化（Protected Variations）。对外屏蔽已归档停用部门，并在服务边界声明式挂载缓存。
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
     * 分页查询指定 {@code ENABLED} 启用部门下的 {@code ACTIVE} 活动用户，逐行核验 {@code sys_user.integrity_mac} 并解密工号与姓名。
     *
     * <p>职责：对不存在或已停用部门返回 {@code 404 DEPARTMENT_NOT_FOUND}，逐行验签解密后按关键字匹配并执行内存切片分页。
     * <p>GRASP：信息专家（Information Expert）。确保下游选人组件只能读取到通过完整性验签的在岗人员档案。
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
        DepartmentEntity dept = departmentRepo.findById(query.departmentId())
                .filter(d -> "ENABLED".equals(d.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "启用部门不存在: " + query.departmentId()));

        String kw = query.keyword() == null ? "" : query.keyword().trim().toLowerCase(Locale.ROOT);
        List<UserEntity> activeUsers = userRepo.findByDepartmentIdAndStatusOrderByIdAsc(dept.getId(), "ACTIVE");
        List<DepartmentUserItemResult> matched = new ArrayList<>();
        for (UserEntity u : activeUsers) {
            hmacSupport.verifyUserIntegrity(u);
            String name = hmacSupport.decryptUserName(u);
            String safeNo = hmacSupport.decryptUserNumberOrUsername(u);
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
     * 按永久不可变 {@code subject} 查询 {@code ACTIVE} 活动用户的学工号与真实姓名（强制行级 HMAC 验签，挂载 {@code rbac:user-lookup} 缓存）。
     *
     * <p>职责：快速拒绝空白 {@code subject}，对不存在或非活动用户返回 {@code 404 USER_NOT_FOUND}，验签通过后解密工号与姓名。
     * <p>GRASP：信息专家（Information Expert）。字节级对齐上游业务系统 {@code IdentityUserResponse(userId, no, name)} 外部契约。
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
        UserEntity user = userRepo.findBySubject(subject.trim())
                .filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.USER_NOT_FOUND, "有效用户不存在: " + subject));
        hmacSupport.verifyUserIntegrity(user);
        String name = hmacSupport.decryptUserName(user);
        String safeNo = hmacSupport.decryptUserNumberOrUsername(user);
        return new LookupUserResult(user.getSubject(), safeNo, name);
    }

    /**
     * 校验分页页码（{@code >= 1}）与每页条数（{@code 1..100}）合法性，越界立即快速失败返回 {@code 400 INVALID_ARGUMENT}。
     *
     * <p>职责：遵循审查红线 4 在进入缓存与数据库前执行零 I/O 参数边界快检。
     *
     * @param page     1 基页码
     * @param pageSize 每页记录数上限
     */
    public static void validatePaging(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(BusinessErrorCode.INVALID_ARGUMENT, "分页参数越界：须满足 page >= 1 且 1 <= pageSize <= 100");
        }
    }
}
