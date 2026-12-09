package com.xmu.rbac3.infrastructure.persistence.repository;

import com.xmu.rbac3.infrastructure.persistence.entity.ApiOperationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.AuditLogEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRoleMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintRuleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.ConstraintUiMemberEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleHierarchyEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.RoleUiResourceEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionActiveRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SessionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.TokenRevocationEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiApiMappingEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UiResourceEntity;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 角色、继承图、UI/API 资源、RBAC2 约束、会话与审计的共享 Spring Data JPA 仓储集合。 */
public final class RoleConstraintSessionJpaRepositories {

    private RoleConstraintSessionJpaRepositories() {}

    public interface RoleJpaRepository extends JpaRepository<RoleEntity, Long> {
        Optional<RoleEntity> findByCode(String code);

        List<RoleEntity> findAllByOrderByIdAsc();

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select r from RoleEntity r where r.id = :id")
        Optional<RoleEntity> findByIdForUpdate(@Param("id") long id);

        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("update RoleEntity r set r.closureVersion = r.closureVersion + 1 where r.id in :roleIds")
        int bumpClosureVersions(@Param("roleIds") Collection<Long> roleIds);
    }

    public interface RoleHierarchyJpaRepository
            extends JpaRepository<RoleHierarchyEntity, RoleHierarchyEntity.EdgeKey> {
        List<RoleHierarchyEntity> findAll();
    }

    public interface RoleUiResourceJpaRepository
            extends JpaRepository<RoleUiResourceEntity, RoleUiResourceEntity.GrantKey> {
        List<RoleUiResourceEntity> findByIdSystemIdAndIdRoleId(long systemId, long roleId);

        List<RoleUiResourceEntity> findByIdSystemId(long systemId);

        List<RoleUiResourceEntity> findByIdSystemIdAndIdRoleIdIn(long systemId, Collection<Long> roleIds);

        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from RoleUiResourceEntity g where g.id.systemId = :systemId and g.id.roleId = :roleId")
        int deleteBySystemIdAndRoleId(@Param("systemId") long systemId, @Param("roleId") long roleId);
    }

    public interface ConstraintRuleJpaRepository extends JpaRepository<ConstraintRuleEntity, Long> {
        List<ConstraintRuleEntity> findBySystemIdOrderByIdAsc(long systemId);

        List<ConstraintRuleEntity> findBySystemIdAndStatusOrderByIdAsc(long systemId, String status);

        Optional<ConstraintRuleEntity> findBySystemIdAndCode(long systemId, String code);
    }

    public interface ConstraintRoleMemberJpaRepository
            extends JpaRepository<ConstraintRoleMemberEntity, ConstraintRoleMemberEntity.MemberKey> {
        List<ConstraintRoleMemberEntity> findByIdConstraintId(long constraintId);

        List<ConstraintRoleMemberEntity> findByIdConstraintIdIn(Collection<Long> constraintIds);

        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from ConstraintRoleMemberEntity m where m.id.constraintId = :constraintId")
        int deleteByConstraintId(@Param("constraintId") long constraintId);
    }

    public interface ConstraintUiMemberJpaRepository
            extends JpaRepository<ConstraintUiMemberEntity, ConstraintUiMemberEntity.UiMemberKey> {
        List<ConstraintUiMemberEntity> findByIdConstraintId(long constraintId);

        List<ConstraintUiMemberEntity> findByIdConstraintIdIn(Collection<Long> constraintIds);

        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from ConstraintUiMemberEntity m where m.id.constraintId = :constraintId")
        int deleteByConstraintId(@Param("constraintId") long constraintId);
    }

    public interface SessionJpaRepository extends JpaRepository<SessionEntity, Long> {
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select s from SessionEntity s where s.id = :id")
        Optional<SessionEntity> findByIdForUpdate(@Param("id") long id);

        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("update SessionEntity s set s.status = 'REVOKED' where s.userId = :userId and s.status = 'ACTIVE'")
        int revokeAllActiveByUserId(@Param("userId") long userId);
    }

    public interface SessionActiveRoleJpaRepository
            extends JpaRepository<SessionActiveRoleEntity, SessionActiveRoleEntity.ActiveKey> {
        List<SessionActiveRoleEntity> findByIdSessionId(long sessionId);

        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from SessionActiveRoleEntity a where a.id.sessionId = :sessionId")
        int deleteBySessionId(@Param("sessionId") long sessionId);
    }

    public interface UiResourceJpaRepository extends JpaRepository<UiResourceEntity, Long> {
        List<UiResourceEntity> findBySystemIdOrderByIdAsc(long systemId);

        Optional<UiResourceEntity> findBySystemIdAndCode(long systemId, String code);
    }

    public interface ApiOperationJpaRepository extends JpaRepository<ApiOperationEntity, Long> {
        List<ApiOperationEntity> findBySystemIdOrderByIdAsc(long systemId);

        Optional<ApiOperationEntity> findBySystemIdAndOperationId(long systemId, String operationId);
    }

    public interface UiApiMappingJpaRepository
            extends JpaRepository<UiApiMappingEntity, UiApiMappingEntity.MappingKey> {
        List<UiApiMappingEntity> findByIdSystemId(long systemId);
    }

    public interface TokenRevocationJpaRepository extends JpaRepository<TokenRevocationEntity, String> {
        boolean existsByJti(String jti);
    }

    public interface AuditLogJpaRepository extends JpaRepository<AuditLogEntity, Long> {
        Optional<AuditLogEntity> findByRequestId(String requestId);

        Page<AuditLogEntity> findAllByOrderByOccurredAtDescIdDesc(Pageable pageable);

        Page<AuditLogEntity> findBySourceSystemCodeOrderByOccurredAtDescIdDesc(String sourceSystemCode, Pageable pageable);
    }
}
