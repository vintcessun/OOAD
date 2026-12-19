package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.RoleConstraintSessionJpaRepositories.TokenRevocationJpaRepository;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Servlet 令牌状态只读加载器：以单连接完成撤销检查和用户/部门联查，保持持久化与缓存协调分离。 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ServletTokenStateReader {
    private final TokenRevocationJpaRepository revocations;
    private final UserJpaRepository users;
    private final HmacIntegrityPersistenceSupport integrity;

    /** GRASP 信息专家：集中装配撤销名单与完整验签用户行所需的窄查询依赖。 */
    public ServletTokenStateReader(TokenRevocationJpaRepository revocations, UserJpaRepository users,
                                   HmacIntegrityPersistenceSupport integrity) {
        this.revocations = revocations;
        this.users = users;
        this.integrity = integrity;
    }

    /** 已实时校验的用户与归属部门，供安全协调层复用，禁止跨请求缓存令牌存活状态。 */
    public record VerifiedTokenState(UserEntity user, DepartmentEntity department) { }

    /** GRASP 信息专家：单个只读事务执行两条 SQL，保留撤销、验签、账号及部门检查顺序。 */
    @Transactional(readOnly = true)
    public VerifiedTokenState readVerifiedTokenState(String jti, String subject, long tokenVersion) {
        if (revocations.existsByJti(jti)) {
            throw new BusinessException(BusinessErrorCode.TOKEN_REVOKED, "访问令牌已退出撤销");
        }
        var rows = users.findTokenUserAndDepartment(subject);
        if (rows.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "令牌主体不存在");
        }
        UserEntity user = (UserEntity) rows.getFirst()[0];
        integrity.verifyUserIntegrity(user);
        if (user.getTokenVersion() != tokenVersion) {
            throw new BusinessException(BusinessErrorCode.TOKEN_REVOKED, "账号状态或口令已变更，旧令牌已失效");
        }
        if (!"ACTIVE".equals(user.getStatus())) {
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户账号已停用或已删除");
        }
        DepartmentEntity department = (DepartmentEntity) rows.getFirst()[1];
        if (department == null) {
            throw new BusinessException(BusinessErrorCode.DEPARTMENT_NOT_FOUND, "归属部门不存在");
        }
        return new VerifiedTokenState(user, department);
    }
}
