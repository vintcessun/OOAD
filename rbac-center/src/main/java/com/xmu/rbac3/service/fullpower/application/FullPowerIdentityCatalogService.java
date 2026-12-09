package com.xmu.rbac3.service.fullpower.application;

import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerAccountPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionCollaborators;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSessionPersistencePort;
import com.xmu.rbac3.service.fullpower.domain.FullPowerSystemAuthContext;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserAccount;
import com.xmu.rbac3.service.fullpower.domain.FullPowerUserSession;
import com.xmu.rbac3.service.port.constraint.ConstraintEvaluatorRegistry;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import com.xmu.rbac3.service.port.error.BusinessException;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.JwtTokenPort;
import com.xmu.rbac3.service.port.security.CryptoAndTokenPorts.PasswordCryptoPort;
import com.xmu.rbac3.service.port.security.OperatorContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;

/**
 * FullPower 账号与会话目录服务：负责加载或恢复满血对象并按各自职责挂载窄协作者（{@link FullPowerAccountCollaborators} /
 * {@link FullPowerSessionCollaborators}）。
 *
 * <p>设计整改说明（消除审查项 C01 与 H02）：
 * <ul>
 *   <li>将原 {@code loadCurrentSession(actor, boolean forUpdate)} 拆分为语义明确的只读加载 {@link #loadCurrentSession}
 *       与悲观锁定加载 {@link #loadCurrentSessionForUpdate}，彻底清除跨层 {@code boolean} 控制耦合；</li>
 *   <li>账号协作者与会话协作者分别封装，不再强迫会话对象携带口令哈希端口或账号写端口。</li>
 * </ul>
 */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "app.backend-strategy", havingValue = "fullpower")
public class FullPowerIdentityCatalogService {

    private final FullPowerAccountPersistencePort accountPersistencePort;
    private final FullPowerSessionPersistencePort sessionPersistencePort;
    private final FullPowerAccountCollaborators accountCollaborators;
    private final FullPowerSessionCollaborators sessionCollaborators;

    /**
     * 装配按消费者隔离的账号持久化端口、会话持久化端口、密码学/JWT 端口与约束评估注册表。
     *
     * <p>职责：分别构建专供满血账号使用的 {@link FullPowerAccountCollaborators} 与专供满血会话使用的 {@link FullPowerSessionCollaborators}。
     * <p>GRASP：创建者（Creator）与纯虚构（Pure Fabrication）。集中托管满血对象的加载与 {@code reattachCollaborators} 闭环。
     *
     * @param accountPersistencePort      满血账号窄持久化端口
     * @param sessionPersistencePort      满血会话窄持久化端口
     * @param passwordCryptoPort          口令哈希与比对端口
     * @param jwtTokenPort                RS256 JWT 签发与验签端口
     * @param constraintEvaluatorRegistry 动态约束评估器注册表
     */
    public FullPowerIdentityCatalogService(
            FullPowerAccountPersistencePort accountPersistencePort,
            FullPowerSessionPersistencePort sessionPersistencePort,
            PasswordCryptoPort passwordCryptoPort,
            JwtTokenPort jwtTokenPort,
            ConstraintEvaluatorRegistry constraintEvaluatorRegistry) {
        this.accountPersistencePort = accountPersistencePort;
        this.sessionPersistencePort = sessionPersistencePort;
        this.accountCollaborators = new FullPowerAccountCollaborators(
                accountPersistencePort, passwordCryptoPort, jwtTokenPort, constraintEvaluatorRegistry);
        this.sessionCollaborators = new FullPowerSessionCollaborators(
                sessionPersistencePort, jwtTokenPort, constraintEvaluatorRegistry);
    }

    /**
     * 返回供满血用户账号对象重附加的窄协作者集合（只读访问器）。
     *
     * @return 满血账号协作者集合
     */
    public FullPowerAccountCollaborators accountCollaborators() {
        return accountCollaborators;
    }

    /**
     * 返回供满血用户会话对象重附加的窄协作者集合（只读访问器）。
     *
     * @return 满血会话协作者集合
     */
    public FullPowerSessionCollaborators sessionCollaborators() {
        return sessionCollaborators;
    }

    /**
     * 按登录用户名加载满血账号并挂载账号协作者；未知账号记录安全日志并快速返回 {@code 401 UNAUTHENTICATED}。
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
     * @param userId 用户主键 ID
     * @return 已锁定并附加协作者的满血用户账号对象
     */
    public FullPowerUserAccount loadAccountForUpdate(long userId) {
        return accountPersistencePort.loadUserAccountForUpdate(userId).reattachCollaborators(accountCollaborators);
    }

    /**
     * 加载目标业务系统的会话认证与动态约束上下文。
     *
     * @param systemCode 业务系统唯一编码
     * @return 系统鉴权与约束上下文值对象
     */
    public FullPowerSystemAuthContext loadSystemContext(String systemCode) {
        return accountPersistencePort.loadSystemAuthContext(systemCode);
    }

    /**
     * 普通只读加载当前操作者的满血会话对象并挂载会话协作者（不申请数据库排他行锁）。
     *
     * <p>职责：服务于 {@code /auth/me}、权限自检与激活角色只读查询路径，消除原 {@code forUpdate = false} 布尔控制参数。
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
     * <p>职责：服务于登出撤销与切换激活角色等需要串行化会话状态变更的写事务路径，消除原 {@code forUpdate = true} 布尔控制参数。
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
