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
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 角色、继承图、UI/API 资源、RBAC2 约束、会话与审计的共享 Spring Data JPA 仓储集合（遵循审查红线 5：所有 JPQL 严格收口在持久化仓储层）。
 */
public final class RoleConstraintSessionJpaRepositories {

    /**
     * 私有构造器，禁止实例化仓储接口分组容器。
     */
    private RoleConstraintSessionJpaRepositories() {
    }

    /**
     * 全局角色表（{@code sys_role}）JPA 仓储接口。
     */
    public interface RoleJpaRepository extends JpaRepository<RoleEntity, Long> {

        /** 按全局唯一角色编码查询角色实体。 */
        Optional<RoleEntity> findByCode(String code);

        /** 按主键升序查询全部全局角色。 */
        List<RoleEntity> findAllByOrderByIdAsc();

        /** 加悲观写锁按主键查询角色实体，串行化单角色直接赋权并发更新。 */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select r from RoleEntity r where r.id = :id")
        Optional<RoleEntity> findByIdForUpdate(@Param("id") long id);

        /** 批量递增受影响角色及祖先角色的 {@code closure_version}，并自动刷入与清空一级缓存防陈旧状态。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("update RoleEntity r set r.closureVersion = r.closureVersion + 1 where r.id in :roleIds")
        int bumpClosureVersions(@Param("roleIds") Collection<Long> roleIds);

        /** 仅投影查询候选角色 ID 集合中真实存在的角色主键集合（零冗余列加载，消除印记耦合）。 */
        @Query("select r.id from RoleEntity r where r.id in :roleIds")
        Set<Long> findExistingIds(@Param("roleIds") Collection<Long> roleIds);
    }

    /**
     * 全局角色继承有向边表（{@code sys_role_hierarchy}）JPA 仓储接口。
     */
    public interface RoleHierarchyJpaRepository
            extends JpaRepository<RoleHierarchyEntity, RoleHierarchyEntity.EdgeKey> {

        /** 查询全局全部角色继承边记录。 */
        @Override
        List<RoleHierarchyEntity> findAll();

        /** 判断指定角色是否在全局继承图中作为上级或下级被引用。 */
        boolean existsByIdSeniorRoleIdOrIdJuniorRoleId(long seniorRoleId, long juniorRoleId);
    }

    /**
     * 角色按系统直接 UI 授权表（{@code sys_role_ui_resource}）JPA 仓储接口。
     */
    public interface RoleUiResourceJpaRepository
            extends JpaRepository<RoleUiResourceEntity, RoleUiResourceEntity.GrantKey> {

        /** 查询指定系统与指定角色的全部直接 UI 授权记录。 */
        List<RoleUiResourceEntity> findByIdSystemIdAndIdRoleId(long systemId, long roleId);

        /** 查询指定业务系统的全部角色直接 UI 授权记录。 */
        List<RoleUiResourceEntity> findByIdSystemId(long systemId);

        /** 查询指定系统下一组角色的直接 UI 授权记录。 */
        List<RoleUiResourceEntity> findByIdSystemIdAndIdRoleIdIn(long systemId, Collection<Long> roleIds);

        /** 批量清空单角色在指定系统的原有直接 UI 授权，并自动清理一级缓存以安全重新插入签名行。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from RoleUiResourceEntity g where g.id.systemId = :systemId and g.id.roleId = :roleId")
        int deleteBySystemIdAndRoleId(@Param("systemId") long systemId, @Param("roleId") long roleId);

        /** 判断指定角色是否仍在任一系统中持有直接 UI 授权记录。 */
        boolean existsByIdRoleId(long roleId);

        /** 判断指定 UI 资源节点是否仍被任一角色直接授权引用。 */
        boolean existsByIdUiResourceId(long uiResourceId);
    }

    /**
     * RBAC2 约束规则主表（{@code sys_constraint_rule}）JPA 仓储接口。
     */
    public interface ConstraintRuleJpaRepository extends JpaRepository<ConstraintRuleEntity, Long> {

        /** 按主键升序查询指定业务系统的全部约束规则。 */
        List<ConstraintRuleEntity> findBySystemIdOrderByIdAsc(long systemId);

        /** 只替换成员时 JPA 不会自动更新规则头，仍须按原版本做一次乐观锁更新。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("update ConstraintRuleEntity c set c.version = c.version + 1 where c.id = :id and c.version = :version")
        int bumpMemberVersion(@Param("id") long id, @Param("version") long version);

        /** 查询指定业务系统下特定状态的约束规则列表。 */
        List<ConstraintRuleEntity> findBySystemIdAndStatusOrderByIdAsc(long systemId, String status);

        /** 按系统 ID 与同系统唯一规则编码查询约束规则。 */
        Optional<ConstraintRuleEntity> findBySystemIdAndCode(long systemId, String code);
    }

    /**
     * 约束规则角色成员子表（{@code sys_constraint_role_member}）JPA 仓储接口。
     */
    public interface ConstraintRoleMemberJpaRepository
            extends JpaRepository<ConstraintRoleMemberEntity, ConstraintRoleMemberEntity.MemberKey> {

        /** 查询单条约束规则关联的全部角色成员记录。 */
        List<ConstraintRoleMemberEntity> findByIdConstraintId(long constraintId);

        /** 批量查询多条约束规则关联的角色成员记录，避免 N+1 查询。 */
        List<ConstraintRoleMemberEntity> findByIdConstraintIdIn(Collection<Long> constraintIds);

        /** 物理清理指定约束规则的全部角色成员子表记录。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from ConstraintRoleMemberEntity m where m.id.constraintId = :constraintId")
        int deleteByConstraintId(@Param("constraintId") long constraintId);

        /** 判断指定角色是否被任一约束规则成员子表引用。 */
        boolean existsByIdRoleId(long roleId);
    }

    /**
     * 约束规则 UI 权限成员子表（{@code sys_constraint_ui_member}）JPA 仓储接口。
     */
    public interface ConstraintUiMemberJpaRepository
            extends JpaRepository<ConstraintUiMemberEntity, ConstraintUiMemberEntity.UiMemberKey> {

        /** 查询单条约束规则关联的全部 UI 资源成员记录。 */
        List<ConstraintUiMemberEntity> findByIdConstraintId(long constraintId);

        /** 批量查询多条约束规则关联的 UI 资源成员记录。 */
        List<ConstraintUiMemberEntity> findByIdConstraintIdIn(Collection<Long> constraintIds);

        /** 物理清理指定约束规则的全部 UI 资源成员子表记录。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from ConstraintUiMemberEntity m where m.id.constraintId = :constraintId")
        int deleteByConstraintId(@Param("constraintId") long constraintId);

        /** 判断指定 UI 资源节点是否被任一约束规则成员子表引用。 */
        boolean existsByIdUiResourceId(long uiResourceId);
    }

    /**
     * 用户单系统会话主表（{@code sys_session}）JPA 仓储接口。
     */
    public interface SessionJpaRepository extends JpaRepository<SessionEntity, Long> {

        /** 一次取得会话与系统版本，信息专家减少独立读取且保留缺失系统的错误语义。 */
        @Query("select s, y from SessionEntity s left join SystemEntity y on y.id = s.systemId where s.id = :id")
        List<Object[]> findSessionAndSystem(@Param("id") long id);

        /** 加悲观写锁按会话主键查询会话实体。 */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select s from SessionEntity s where s.id = :id")
        Optional<SessionEntity> findByIdForUpdate(@Param("id") long id);

        /** 在用户改密或停用时批量撤销该用户名下全部活跃会话。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("update SessionEntity s set s.status = 'REVOKED' where s.userId = :userId and s.status = 'ACTIVE'")
        int revokeAllActiveByUserId(@Param("userId") long userId);
    }

    /**
     * 会话当前激活直接角色子表（{@code sys_session_active_role}）JPA 仓储接口。
     */
    public interface SessionActiveRoleJpaRepository
            extends JpaRepository<SessionActiveRoleEntity, SessionActiveRoleEntity.ActiveKey> {

        /** 查询指定会话当前已激活的全部直接角色关联记录。 */
        List<SessionActiveRoleEntity> findByIdSessionId(long sessionId);

        /** 精确联表读取激活角色闭包版本，信息专家避免全表扫描并保留已删除角色的负版本指纹。 */
        @Query("select a.id.roleId, r.closureVersion from SessionActiveRoleEntity a "
                + "left join RoleEntity r on r.id = a.id.roleId where a.id.sessionId = :sessionId order by a.id.roleId")
        List<Object[]> findActiveRoleClosureVersions(@Param("sessionId") long sessionId);

        /** 清空指定会话原有的激活角色集合并同步刷新一级缓存。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from SessionActiveRoleEntity a where a.id.sessionId = :sessionId")
        int deleteBySessionId(@Param("sessionId") long sessionId);

        /** 判断指定角色是否仍存在于会话激活角色记录中。 */
        boolean existsByIdRoleId(long roleId);
    }

    /**
     * 业务系统 UI 资源树表（{@code sys_ui_resource}）JPA 仓储接口。
     */
    public interface UiResourceJpaRepository extends JpaRepository<UiResourceEntity, Long> {

        /** 按主键升序查询指定业务系统的全部 UI 资源节点。 */
        List<UiResourceEntity> findBySystemIdOrderByIdAsc(long systemId);

        /** 按系统 ID 与 UI 权限短码查询单个 UI 节点。 */
        Optional<UiResourceEntity> findBySystemIdAndCode(long systemId, String code);
    }

    /**
     * 后端受控 API 操作登记表（{@code sys_api_operation}）JPA 仓储接口。
     */
    public interface ApiOperationJpaRepository extends JpaRepository<ApiOperationEntity, Long> {

        /** 按主键升序查询指定系统已登记的全部后端 API 操作。 */
        List<ApiOperationEntity> findBySystemIdOrderByIdAsc(long systemId);

        /** 按系统 ID 与 {@code operationId} 查询单个后端 API 登记记录。 */
        Optional<ApiOperationEntity> findBySystemIdAndOperationId(long systemId, String operationId);
    }

    /**
     * UI 资源与后端 API 多对多映射表（{@code sys_ui_api_mapping}）JPA 仓储接口。
     */
    public interface UiApiMappingJpaRepository
            extends JpaRepository<UiApiMappingEntity, UiApiMappingEntity.MappingKey> {

        /** 查询指定业务系统的全部 {@code UI <-> API} 映射记录。 */
        List<UiApiMappingEntity> findByIdSystemId(long systemId);

        /** 清理指定系统下某个 UI 资源节点的全部接口映射记录。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from UiApiMappingEntity m where m.id.systemId = :systemId and m.id.uiResourceId = :uiResourceId")
        int deleteBySystemIdAndUiResourceId(@Param("systemId") long systemId, @Param("uiResourceId") long uiResourceId);

        /** 清理指定系统下某个后端 API 操作的全部界面节点映射记录。 */
        @Modifying(flushAutomatically = true, clearAutomatically = true)
        @Query("delete from UiApiMappingEntity m where m.id.systemId = :systemId and m.id.apiOperationId = :apiOperationId")
        int deleteBySystemIdAndApiOperationId(@Param("systemId") long systemId, @Param("apiOperationId") long apiOperationId);
    }

    /**
     * 访问令牌退出撤销名单表（{@code sys_token_revocation}）JPA 仓储接口。
     */
    public interface TokenRevocationJpaRepository extends JpaRepository<TokenRevocationEntity, String> {

        /** 判断给定 JWT 唯一标识 {@code jti} 是否已在退出登录时被撤销。 */
        boolean existsByJti(String jti);
    }

    /**
     * 关系库业务变更权威审计日志表（{@code sys_audit_log}）JPA 仓储接口。
     */
    public interface AuditLogJpaRepository extends JpaRepository<AuditLogEntity, Long> {

        /** 按请求幂等标识查询单条审计日志记录。 */
        Optional<AuditLogEntity> findByRequestId(String requestId);

        /** 按发生时间倒序分页查询全量审计日志。 */
        Page<AuditLogEntity> findAllByOrderByOccurredAtDescIdDesc(Pageable pageable);

        /** 按来源系统过滤并按发生时间倒序分页查询审计日志。 */
        Page<AuditLogEntity> findBySourceSystemCodeOrderByOccurredAtDescIdDesc(String sourceSystemCode, Pageable pageable);
    }
}
