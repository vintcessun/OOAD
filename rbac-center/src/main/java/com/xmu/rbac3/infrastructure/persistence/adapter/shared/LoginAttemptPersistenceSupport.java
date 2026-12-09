package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
import com.xmu.rbac3.infrastructure.persistence.repository.SystemOrgUserJpaRepositories.UserJpaRepository;
import com.xmu.rbac3.service.port.log.OperationalLogPort;
import com.xmu.rbac3.service.port.log.OperationalLogPort.SecurityLogEntry;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 独立新事务（{@code REQUIRES_NEW}）的登录失败计数锁定、行级 HMAC 重签与 MongoDB 安全事件记录器。
 *
 * <p>为什么必须独立于主登录事务：当口令错误时，{@code login()} 抛出 {@code 401 UNAUTHENTICATED} 或 {@code 423 ACCOUNT_LOCKED}
 * 回滚外层事务；通过 {@code REQUIRES_NEW} 独立提交失败次数递增、5 次 15 分钟锁定与重算后的 {@code integrity_mac}，
 * 既保证连续暴力破解必定被锁定，又保证 {@code sys_user} 的行 HMAC 绝不因计数递增而失配。
 */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class LoginAttemptPersistenceSupport {

    public static final int MAX_FAILED_ATTEMPTS = 5;
    public static final Duration LOCKOUT_DURATION = Duration.ofMinutes(15);

    private final UserJpaRepository userRepo;
    private final HmacIntegrityPersistenceSupport hmacSupport;
    private final AfterCommitCacheEvictionSupport cacheEvictionSupport;
    private final OperationalLogPort operationalLogPort;
    private final Environment environment;

    /**
     * 装配用户仓储、行级 HMAC 验签重签组件、提交后缓存淘汰组件、MongoDB 日志端口与运行环境。
     *
     * <p>职责：聚焦登录安全计数与安全事件记录所需的窄依赖，不依赖宽泛的共享仓储集合。
     * <p>GRASP：纯虚构（Pure Fabrication）与低耦合（Low Coupling）。将跨事务边界的安全状态落库从业务主事务剥离，并只注入本组件实际使用的 5 个协作者。
     *
     * @param userRepo             用户 JPA 仓储
     * @param hmacSupport          用户行 HMAC 验签与重签组件
     * @param cacheEvictionSupport 事务提交后单键缓存精确淘汰组件
     * @param operationalLogPort   MongoDB 安全日志记录端口
     * @param environment          Spring 运行环境（用于标注当前后端范式）
     */
    public LoginAttemptPersistenceSupport(
            UserJpaRepository userRepo,
            HmacIntegrityPersistenceSupport hmacSupport,
            AfterCommitCacheEvictionSupport cacheEvictionSupport,
            OperationalLogPort operationalLogPort,
            Environment environment) {
        this.userRepo = userRepo;
        this.hmacSupport = hmacSupport;
        this.cacheEvictionSupport = cacheEvictionSupport;
        this.operationalLogPort = operationalLogPort;
        this.environment = environment;
    }

    /**
     * 在悲观行锁保护的独立事务中递增用户连续登录失败计数；满 5 次时设置 15 分钟锁定期并清零计数，重签用户行 HMAC 并写 MongoDB 安全日志。
     *
     * <p>职责：使用数据库悲观行锁串行化同账号并发口令尝试，原子更新计数、锁定截止时间与行完整性签名。
     * <p>GRASP：信息专家（Information Expert）与保护变化（Protected Variations）。确保无论外层登录事务如何回滚，安全失败计数与行 HMAC 始终一致。
     *
     * @param userId     目标用户主键 ID
     * @param systemCode 登录请求指向的业务系统编码
     * @return 若本次失败触发账号新进入 15 分钟锁定期则返回 {@code true}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordFailedAttemptAndResign(long userId, String systemCode) {
        UserEntity lockedUser = userRepo.findByIdForUpdate(userId).orElse(null);
        if (lockedUser == null) {
            return false;
        }
        hmacSupport.verifyUserIntegrity(lockedUser);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        int nextCount = lockedUser.getFailedLoginCount() + 1;
        boolean newlyLocked = false;
        if (nextCount >= MAX_FAILED_ATTEMPTS) {
            lockedUser.setFailedLoginCount(0);
            lockedUser.setLockedUntil(now.plus(LOCKOUT_DURATION));
            newlyLocked = true;
        } else {
            lockedUser.setFailedLoginCount(nextCount);
        }
        hmacSupport.resignUserRow(lockedUser);
        userRepo.saveAndFlush(lockedUser);

        recordSecurityEvent(
                newlyLocked ? "LOGIN_LOCKOUT_TRIGGERED" : "LOGIN_PASSWORD_MISMATCH",
                newlyLocked ? "HIGH" : "WARN",
                systemCode,
                lockedUser.getSubject(),
                "sys_user",
                String.valueOf(userId),
                newlyLocked
                        ? "连续 5 次口令校验失败，账号已自动锁定 15 分钟至 " + lockedUser.getLockedUntil()
                        : "登录口令校验失败，当前连续失败次数=" + nextCount);
        return newlyLocked;
    }

    /**
     * 在登录成功后清零历史失败计数与已过期的锁定时间、重签用户行 HMAC、提交后精确淘汰该用户查询缓存并写入登录成功安全日志。
     *
     * <p>职责：恢复正常登录用户的锁定状态字段并维护用户行签名与用户查询缓存一致性。
     * <p>GRASP：信息专家（Information Expert）。每次修改 {@code sys_user} 受保护列均同步重算 {@code integrity_mac} 并按明确单键淘汰缓存。
     *
     * @param user       当前登录成功的用户实体
     * @param systemCode 登录目标业务系统编码
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearFailedAttemptsOnSuccess(UserEntity user, String systemCode) {
        if (user.getFailedLoginCount() != 0 || user.getLockedUntil() != null) {
            UserEntity lockedUser = userRepo.findByIdForUpdate(user.getId()).orElseThrow();
            hmacSupport.verifyUserIntegrity(lockedUser);
            lockedUser.setFailedLoginCount(0);
            lockedUser.setLockedUntil(null);
            hmacSupport.resignUserRow(lockedUser);
            userRepo.saveAndFlush(lockedUser);
            cacheEvictionSupport.evictCacheEntryAfterCommit(
                    ServletJpaAndSpringCacheConfig.CACHE_USER_LOOKUP, lockedUser.getSubject());
        }
        recordSecurityEvent(
                "LOGIN_SUCCESS",
                "INFO",
                systemCode,
                user.getSubject(),
                "sys_session",
                user.getSubject(),
                "登录目标业务系统 " + systemCode + " 成功");
    }

    /**
     * 记录认证与会话相关的安全事件至 Spring Data MongoDB {@code rbac_security_logs} 集合。
     *
     * <p>职责：采集当前请求 {@code traceId} 与活跃后端范式名称并委托 {@link OperationalLogPort} 落盘。
     * <p>GRASP：间接（Indirection）。屏蔽日志元数据补齐与底层文档存储端口交互细节。
     *
     * @param eventType    安全事件编码
     * @param severity     严重级别（{@code INFO} / {@code WARN} / {@code HIGH}）
     * @param systemCode   关联业务系统编码
     * @param actorSubject 关联主体标识或尝试登录用户名
     * @param targetTable  关联核心表名
     * @param targetKey    关联记录主键或令牌标识
     * @param detail       脱敏后的安全事件中文说明
     */
    public void recordSecurityEvent(
            String eventType,
            String severity,
            String systemCode,
            String actorSubject,
            String targetTable,
            String targetKey,
            String detail) {
        String traceId = MDC.get("traceId");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        operationalLogPort.recordSecurityEvent(new SecurityLogEntry(
                null,
                traceId,
                environment.getProperty("app.backend-strategy", "structured"),
                eventType,
                severity,
                systemCode,
                actorSubject,
                targetTable,
                targetKey,
                detail,
                Instant.now()));
    }
}
