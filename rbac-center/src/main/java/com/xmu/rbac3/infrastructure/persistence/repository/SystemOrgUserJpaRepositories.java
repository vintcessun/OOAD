package com.xmu.rbac3.infrastructure.persistence.repository;

import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentAllowedRoleEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.DepartmentEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.GrantVersionEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemConstraintSwitchEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.SystemEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.entity.UserRoleEntity;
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

/** 系统、组织部门、用户、用户角色与全局版本协调的共享 Spring Data JPA 仓储集合。 */
public final class SystemOrgUserJpaRepositories {

    private SystemOrgUserJpaRepositories() {}

    public interface SystemJpaRepository extends JpaRepository<SystemEntity, Long> {
        Optional<SystemEntity> findByCode(String code);

        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("update SystemEntity s set s.systemGrantVersion = s.systemGrantVersion + 1 where s.id = :systemId")
        int incrementSystemGrantVersion(@Param("systemId") long systemId);
    }

    public interface SystemConstraintSwitchJpaRepository
            extends JpaRepository<SystemConstraintSwitchEntity, SystemConstraintSwitchEntity.IdKey> {
        List<SystemConstraintSwitchEntity> findByIdSystemId(long systemId);
    }

    public interface DepartmentJpaRepository extends JpaRepository<DepartmentEntity, Long> {
        Optional<DepartmentEntity> findByCode(String code);

        List<DepartmentEntity> findByStatusOrderByIdAsc(String status);

        @Query("select d from DepartmentEntity d where d.status = 'ENABLED' and d.parentId is null order by d.id asc")
        Page<DepartmentEntity> findEnabledRoots(Pageable pageable);

        @Query("select d from DepartmentEntity d where d.status = 'ENABLED' and d.parentId = :parentId order by d.id asc")
        Page<DepartmentEntity> findEnabledByParentId(@Param("parentId") long parentId, Pageable pageable);

        @Query("select d from DepartmentEntity d where d.status = 'ENABLED' "
                + "and (lower(d.name) like lower(concat('%', :kw, '%')) or lower(d.code) like lower(concat('%', :kw, '%'))) "
                + "order by d.id asc")
        Page<DepartmentEntity> searchEnabledByKeyword(@Param("kw") String keyword, Pageable pageable);

        @Query("select distinct d.parentId from DepartmentEntity d where d.status = 'ENABLED' and d.parentId in :parentIds")
        List<Long> findParentIdsHavingEnabledChildren(@Param("parentIds") Collection<Long> parentIds);
    }

    public interface DepartmentAllowedRoleJpaRepository extends JpaRepository<DepartmentAllowedRoleEntity, Long> {
        List<DepartmentAllowedRoleEntity> findByDepartmentId(long departmentId);
    }

    public interface UserJpaRepository extends JpaRepository<UserEntity, Long> {
        Optional<UserEntity> findByUsername(String username);

        Optional<UserEntity> findBySubject(String subject);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select u from UserEntity u where u.id = :id")
        Optional<UserEntity> findByIdForUpdate(@Param("id") long id);

        List<UserEntity> findByDepartmentIdAndStatusOrderByIdAsc(long departmentId, String status);

        List<UserEntity> findByStatusNot(String excludedStatus);
    }

    public interface UserRoleJpaRepository extends JpaRepository<UserRoleEntity, Long> {
        List<UserRoleEntity> findByUserId(long userId);

        List<UserRoleEntity> findByRoleIdIn(Collection<Long> roleIds);
    }

    public interface GrantVersionJpaRepository extends JpaRepository<GrantVersionEntity, Short> {
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select g from GrantVersionEntity g where g.id = 1")
        Optional<GrantVersionEntity> lockSingleton();
    }
}
