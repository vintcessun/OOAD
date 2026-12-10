package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.constraint.ConstraintRuleEngine;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.OperatorContext;
import java.time.Instant;
import java.util.List;

/**
 * FullPower 账号与会话目录服务：负责加载、新建或恢复满血对象并按各自职责挂载窄协作者（{@link FullPowerAccountCollaborators} /
 * {@link FullPowerSessionCollaborators}）。
 *
 * <p>设计收敛说明：
 * <ul>
 *   <li>账号窄协作者仅封装账号持久化与口令哈希端口，不掺杂 {@code JwtTokenPort} 或 {@code ConstraintRuleEngine}；</li>
 *   <li>会话窄协作者封装会话持久化、JWT 验签与约束引擎契约；</li>
 *   <li>登录认证通过后尚无现存会话实例的新建动作由目录服务（{@link #openAuthenticatedSession}）承接（GRASP Creator）。</li>
 * </ul>
 */
public class FullPowerIdentityCatalogService {

    private final FullPowerAccountPersistencePort accountPersistencePort;
    private final FullPowerSessionPersistencePort sessionPersistencePort;
    private final FullPowerAccountCollaborators accountCollaborators;
    private final FullPowerSessionCollaborators sessionCollaborators;

    /**
     * 装配按消费者隔离的账号持久化端口、会话持久化端口、密码学/JWT 端口与约束评估引擎契约。
     *
     * <p>职责：分别构建专供满血账号使用的 {@link FullPowerAccountCollaborators} 与专供满血会话使用的 {@link FullPowerSessionCollaborators}。
     * <p>GRASP：创建者（Creator）与纯虚构（Pure Fabrication）。集中托管满血对象的加载、新建与 {@code reattachCollaborators} 闭环。
     *
     * @param accountPersistencePort 满血账号窄持久化端口
     * @param sessionPersistencePort 满血会话窄持久化端口
     * @param passwordCryptoPort     口令哈希与比对端口
     * @param jwtTokenPort           RS256 JWT 签发与验签端口
     * @param constraintRuleEngine   多态约束评估引擎契约
     */
    public FullPowerIdentityCatalogService(
            FullPowerAccountPersistencePort accountPersistencePort,
            FullPowerSessionPersistencePort sessionPersistencePort,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            ConstraintRuleEngine constraintRuleEngine) {
        this.accountPersistencePort = accountPersistencePort;
        this.sessionPersistencePort = sessionPersistencePort;
        this.accountCollaborators = new FullPowerAccountCollaborators(
                accountPersistencePort, passwordCryptoPort);
        this.sessionCollaborators = new FullPowerSessionCollaborators(
                sessionPersistencePort, jwtTokenPort, constraintRuleEngine);
    }

    /**
     * 返回供满血用户账号对象重附加的窄协作者集合（只读访问器）。
     *
     * <p>职责：支持测试或缓存反序列化场景显式恢复账号协作者。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 满血账号协作者集合
     */
    public FullPowerAccountCollaborators accountCollaborators() {
        return accountCollaborators;
    }

    /**
     * 返回供满血用户会话对象重附加的窄协作者集合（只读访问器）。
     *
     * <p>职责：支持测试或缓存反序列化场景显式恢复会话协作者。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @return 满血会话协作者集合
     */
    public FullPowerSessionCollaborators sessionCollaborators() {
        return sessionCollaborators;
    }

    /**
     * 按登录用户名加载满血账号并挂载账号协作者；未知账号记录安全日志并快速返回 {@code UNAUTHENTICATED}。
     *
     * <p>职责：承接登录入口尚无账号实例时的查询、未知账号审计与协作者附加。
     * <p>GRASP：创建者（Creator）。
     *
     * @param username         登录用户名
     * @param targetSystemCode 登录目标业务系统编码
     * @return 已附加协作者的满血用户账号对象
     */
    public FullPowerUserAccount loadAccountForLogin(String username, String targetSystemCode) {
        FullPowerUserAccount account = accountPersistencePort.findUserAccountByUsername(username).orElse(null);
        if (account == null) {
            accountPersistencePort.recordUnknownUsernameSecurityLog(username, targetSystemCode);
            throw new BusinessException(BusinessErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }
        return account.reattachCollaborators(accountCollaborators);
    }

    /**
     * 加悲观行锁按用户主键加载满血账号并挂载账号协作者供写操作使用。
     *
     * <p>职责：在改密或会话激活角色核验前串行化读取用户直接角色状态。
     * <p>GRASP：创建者（Creator）。
     *
     * @param userId 用户主键 ID
     * @return 已锁定并附加协作者的满血用户账号对象
     */
    public FullPowerUserAccount loadAccountForUpdate(long userId) {
        return accountPersistencePort.loadUserAccountForUpdate(userId).reattachCollaborators(accountCollaborators);
    }

    /**
     * 加载目标业务系统的会话认证与动态约束上下文。
     *
     * <p>职责：为登录初始角色遴选提供目标系统 UI 树与动态约束规则快照。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param systemCode 业务系统唯一编码
     * @return 系统鉴权与约束上下文值对象
     */
    public FullPowerSystemAuthContext loadSystemContext(String systemCode) {
        return accountPersistencePort.loadSystemAuthContext(systemCode);
    }

    /**
     * 在账号自身认证与系统初始激活角色遴选均通过后，持久化开启新的活动会话记录。
     *
     * <p>职责：在尚无单个 {@link FullPowerUserSession} 实例时承接新会话的创建落库，避免让 {@link FullPowerUserAccount} 越界负责会话生命周期。
     * <p>GRASP：创建者（Creator）与高内聚（High Cohesion）。
     *
     * @param userId              已认证用户主键 ID
     * @param systemId            目标业务系统主键 ID
     * @param activeDirectRoleIds 经动态约束校验通过的初始直接激活角色列表
     * @param expiresAt           会话过期时间
     * @return 新建活动会话主键 ID
     */
    public long openAuthenticatedSession(
            long userId,
            long systemId,
            List<Long> activeDirectRoleIds,
            Instant expiresAt) {
        return accountPersistencePort.persistNewActiveSession(userId, systemId, activeDirectRoleIds, expiresAt);
    }

    /**
     * 普通只读加载当前操作者的满血会话对象并挂载会话协作者（不申请数据库排他行锁）。
     *
     * <p>职责：服务于 {@code /auth/me}、权限自检与激活角色只读查询路径。
     * <p>GRASP：创建者（Creator）与高内聚（High Cohesion）。
     *
     * @param actor 当前请求已认证操作者上下文
     * @return 已附加会话协作者的只读满血会话对象
     */
    public FullPowerUserSession loadCurrentSession(OperatorContext actor) {
        return sessionPersistencePort
                .loadUserSession(actor.sessionId(), actor.audienceSystemCode())
                .reattachCollaborators(sessionCollaborators);
    }

    /**
     * 加悲观排他行锁（{@code FOR UPDATE}）加载当前操作者的满血会话对象并挂载会话协作者。
     *
     * <p>职责：服务于登出撤销与切换激活角色等需要串行化会话状态变更的写事务路径。
     * <p>GRASP：创建者（Creator）与高内聚（High Cohesion）。
     *
     * @param actor 当前请求已认证操作者上下文
     * @return 已加锁并附加会话协作者的满血会话对象
     */
    public FullPowerUserSession loadCurrentSessionForUpdate(OperatorContext actor) {
        return sessionPersistencePort
                .loadUserSessionForUpdate(actor.sessionId(), actor.audienceSystemCode())
                .reattachCollaborators(sessionCollaborators);
    }
}
