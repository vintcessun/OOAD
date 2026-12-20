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

/**
 * 业务系统、组织部门树、用户、用户直接角色与全局协调版本号的共享 Spring Data JPA 仓储集合。
 */
public final class SystemOrgUserJpaRepositories {

    /**
     * 私有构造器，禁止实例化仓储接口分组容器。
     */
    private SystemOrgUserJpaRepositories() {
    }

    /**
     * 接入业务系统表（{@code sys_system}）JPA 仓储接口。
     */
    public interface SystemJpaRepository extends JpaRepository<SystemEntity, Long> {

        /** 按唯一系统编码查询业务系统实体。 */
        Optional<SystemEntity> findByCode(String code);

        /** 原子递增指定业务系统的 {@code system_grant_version}，驱动该系统相关的作用域会话缓存键平滑切换。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("update SystemEntity s set s.systemGrantVersion = s.systemGrantVersion + 1 where s.id = :systemId")
        int incrementSystemGrantVersion(@Param("systemId") long systemId);
    }

    /**
     * 系统级六类 RBAC2 约束开关表（{@code sys_system_constraint_switch}）JPA 仓储接口。
     */
    public interface SystemConstraintSwitchJpaRepository
            extends JpaRepository<SystemConstraintSwitchEntity, SystemConstraintSwitchEntity.IdKey> {

        /** 0 为独立的全局约束空间，其他 ID 由外键绑定真实业务系统。 */
        @Modifying(flushAutomatically = true)
        @Query(value = "INSERT INTO sys_constraint_owner(id, business_system_id) VALUES (:id, :businessId)", nativeQuery = true)
        void insertOwner(@Param("id") long id, @Param("businessId") Long businessId);

        /** 读取全局三类或指定系统六类开关。 */
        List<SystemConstraintSwitchEntity> findByIdSystemId(long systemId);
    }

    /**
     * 单根组织部门树表（{@code sys_department}）JPA 仓储接口。
     */
    public interface DepartmentJpaRepository extends JpaRepository<DepartmentEntity, Long> {

        /** 按唯一部门编码查询部门实体。 */
        Optional<DepartmentEntity> findByCode(String code);

        /** 按状态过滤并按主键升序查询部门列表。 */
        List<DepartmentEntity> findByStatusOrderByIdAsc(String status);

        /** 分页查询全部处于 {@code ENABLED} 启用态的顶层根部门。 */
        @Query("select d from DepartmentEntity d where d.status = 'ENABLED' and d.parentId is null order by d.id asc")
        Page<DepartmentEntity> findEnabledRoots(Pageable pageable);

        /** 分页查询指定父部门下全部处于 {@code ENABLED} 启用态的直接子部门。 */
        @Query("select d from DepartmentEntity d where d.status = 'ENABLED' and d.parentId = :parentId order by d.id asc")
        Page<DepartmentEntity> findEnabledByParentId(@Param("parentId") long parentId, Pageable pageable);

        /** 按关键字（匹配部门名称或编码）分页搜索处于 {@code ENABLED} 启用态的部门。 */
        @Query("select d from DepartmentEntity d where d.status = 'ENABLED' "
                + "and (lower(d.name) like lower(concat('%', :kw, '%')) or lower(d.code) like lower(concat('%', :kw, '%'))) "
                + "order by d.id asc")
        Page<DepartmentEntity> searchEnabledByKeyword(@Param("kw") String keyword, Pageable pageable);

        /** 批量找出给定父部门 ID 集合中至少拥有一个启用态子部门的父部门 ID 列表。 */
        @Query("select distinct d.parentId from DepartmentEntity d where d.status = 'ENABLED' and d.parentId in :parentIds")
        List<Long> findParentIdsHavingEnabledChildren(@Param("parentIds") Collection<Long> parentIds);

        /** 判断指定部门下是否存在任何直接子部门（无论启用或停用）。 */
        boolean existsByParentId(long parentId);
    }

    /**
     * 部门角色准入清单表（{@code sys_department_allowed_role}）JPA 仓储接口。
     */
    public interface DepartmentAllowedRoleJpaRepository extends JpaRepository<DepartmentAllowedRoleEntity, Long> {

        /** 查询指定部门允许指派的全部角色关联记录。 */
        List<DepartmentAllowedRoleEntity> findByDepartmentId(long departmentId);

        /** 判断指定角色是否被任一部门角色准入白名单引用。 */
        boolean existsByRoleId(long roleId);

        /** 清空指定部门原有的全部准入角色白名单记录。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from DepartmentAllowedRoleEntity a where a.departmentId = :departmentId")
        int deleteByDepartmentId(@Param("departmentId") long departmentId);
    }

    /**
     * 统一用户主表（{@code sys_user}）JPA 仓储接口。
     */
    public interface UserJpaRepository extends JpaRepository<UserEntity, Long> {

        /** 按唯一登录用户名查询用户实体。 */
        Optional<UserEntity> findByUsername(String username);

        /** 按永久不可变主体标识 {@code subject} 查询用户实体。 */
        Optional<UserEntity> findBySubject(String subject);

        /** 联表读取完整用户验签行与部门，信息专家集中查询，保留缺失部门供入口按原顺序裁决。 */
        @Query("select u, d from UserEntity u left join DepartmentEntity d on d.id = u.departmentId where u.subject = :subject")
        List<Object[]> findTokenUserAndDepartment(@Param("subject") String subject);

        /** 加悲观写锁按用户主键查询用户实体，用于串行化口令变更与连续失败锁定计数。 */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select u from UserEntity u where u.id = :id")
        Optional<UserEntity> findByIdForUpdate(@Param("id") long id);

        /** 按部门与用户状态查询有序用户列表。 */
        List<UserEntity> findByDepartmentIdAndStatusOrderByIdAsc(long departmentId, String status);

        /** 查询全部不等于排除状态（如非 {@code DELETED}）的用户列表。 */
        List<UserEntity> findByStatusNot(String excludedStatus);

        /** 按归属部门查询不等于排除状态的用户列表。 */
        List<UserEntity> findByDepartmentIdAndStatusNot(long departmentId, String excludedStatus);

        /** 判断指定部门下是否存在任何现存或历史逻辑删除的用户记录。 */
        boolean existsByDepartmentId(long departmentId);

        /** 按归属部门与账号状态分组统计用户数量，消除组织树组装时的全表加载。 */
        @Query("select u.departmentId, u.status, count(u) from UserEntity u group by u.departmentId, u.status")
        List<Object[]> countUsersGroupedByDepartmentAndStatus();

        /** 在数据库侧按操作者管辖物化路径前缀、可选精确部门与可选状态分页筛选非删除用户（无关键词时直接走数据库分页）。 */
        @Query("select u from UserEntity u join DepartmentEntity d on d.id = u.departmentId "
                + "where u.status <> 'DELETED' "
                + "and d.path like concat(:deptPathPrefix, '%') "
                + "and (:exactDeptId is null or u.departmentId = :exactDeptId) "
                + "and (:status is null or u.status = :status) "
                + "order by u.id asc")
        Page<UserEntity> findScopedUsersPaged(
                @Param("deptPathPrefix") String deptPathPrefix,
                @Param("exactDeptId") Long exactDeptId,
                @Param("status") String status,
                Pageable pageable);

        /** 在数据库侧按登录名、主体标识或精确盲索引（姓名/学工号/电话）下推分页检索管辖范围内用户。 */
        @Query("select u from UserEntity u join DepartmentEntity d on d.id = u.departmentId "
                + "where u.status <> 'DELETED' "
                + "and d.path like concat(:deptPathPrefix, '%') "
                + "and (:exactDeptId is null or u.departmentId = :exactDeptId) "
                + "and (:status is null or u.status = :status) "
                + "and (lower(u.username) like lower(concat('%', :kw, '%')) "
                + "     or lower(u.subject) like lower(concat('%', :kw, '%')) "
                + "     or u.nameLookupHmac = :blindHmac "
                + "     or u.noLookupHmac = :blindHmac "
                + "     or u.phoneLookupHmac = :blindHmac) "
                + "order by u.id asc")
        Page<UserEntity> searchScopedUsersByIndexedKeywordPaged(
                @Param("deptPathPrefix") String deptPathPrefix,
                @Param("exactDeptId") Long exactDeptId,
                @Param("status") String status,
                @Param("kw") String keyword,
                @Param("blindHmac") String blindHmac,
                Pageable pageable);

        /** 在数据库侧按管辖物化路径前缀、可选精确部门与状态筛选候选用户（仅在加密姓名/工号模糊子串未命中盲索引时作有界回退）。 */
        @Query("select u from UserEntity u join DepartmentEntity d on d.id = u.departmentId "
                + "where u.status <> 'DELETED' "
                + "and d.path like concat(:deptPathPrefix, '%') "
                + "and (:exactDeptId is null or u.departmentId = :exactDeptId) "
                + "and (:status is null or u.status = :status) "
                + "order by u.id asc")
        List<UserEntity> findScopedUsers(
                @Param("deptPathPrefix") String deptPathPrefix,
                @Param("exactDeptId") Long exactDeptId,
                @Param("status") String status);
    }

    /**
     * 用户直接角色指派关系表（{@code sys_user_role}）JPA 仓储接口。
     */
    public interface UserRoleJpaRepository extends JpaRepository<UserRoleEntity, Long> {

        /** 查询指定用户直接指派的全部角色关系记录。 */
        List<UserRoleEntity> findByUserId(long userId);

        /** 查询直接持有一组角色中任意角色的用户关系记录。 */
        List<UserRoleEntity> findByRoleIdIn(Collection<Long> roleIds);

        /** 判断指定角色是否被任一用户直接持有。 */
        boolean existsByRoleId(long roleId);

        /** 清空指定用户原有的全部直接角色指派记录。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from UserRoleEntity ur where ur.userId = :userId")
        int deleteByUserId(@Param("userId") long userId);

        /** 移除指定用户的单条直接角色指派记录。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from UserRoleEntity ur where ur.userId = :userId and ur.roleId = :roleId")
        int deleteByUserIdAndRoleId(@Param("userId") long userId, @Param("roleId") long roleId);
    }

    /**
     * L3 全局继承图与静态约束单行协调锁表（{@code sys_grant_version}）JPA 仓储接口。
     */
    public interface GrantVersionJpaRepository extends JpaRepository<GrantVersionEntity, Short> {

        /** 对 {@code id = 1} 单例协调行施加悲观写锁，阻断并发反向加边成环 Write Skew。 */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select g from GrantVersionEntity g where g.id = 1")
        Optional<GrantVersionEntity> lockSingleton();

        /** 普通授权可并行，但需和修改角色图、约束规则的写事务互斥。 */
        @Lock(LockModeType.PESSIMISTIC_READ)
        @Query("select g from GrantVersionEntity g where g.id = 1")
        Optional<GrantVersionEntity> shareSingleton();
    }
}
