package com.xmu.rbac3.infrastructure.persistence.adapter.shared;

import com.xmu.rbac3.config.ServletJpaAndSpringCacheConfig;
import com.xmu.rbac3.infrastructure.persistence.entity.UserEntity;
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

    private final SharedRbacPersistenceSupport support;
    private final OperationalLogPort operationalLogPort;
    private final Environment environment;

    /**
     * 责任：装配共享持久化底座、MongoDB 日志端口与运行策略环境。
     *
     * <p>GRASP：纯虚构（Pure Fabrication）。将跨事务边界的安全状态落库从业务用例主事务剥离。
     */
    public LoginAttemptPersistenceSupport(
            SharedRbacPersistenceSupport support,
            OperationalLogPort operationalLogPort,
            Environment environment) {
        this.support = support;
        this.operationalLogPort = operationalLogPort;
        this.environment = environment;
    }

    /**
     * 责任：在悲观行锁保护的独立事务中递增用户连续登录失败计数；满 5 次时设置 15 分钟锁定期并清零计数，重签用户行 HMAC 并写 MongoDB 安全日志。
     *
     * <p>GRASP：信息专家与保护变化（Information Expert &amp; Protected Variations）。使用数据库悲观行锁串行化同账号并发撞库，确保计数与行 HMAC 原子一致。
     *
     * @return 若本次失败触发账号进入锁定期则返回 {@code true}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordFailedAttemptAndResign(long userId, String systemCode) {
        UserEntity lockedUser = support.userRepo().findByIdForUpdate(userId).orElse(null);
        if (lockedUser == null) {
            return false;
        }
        support.verifyUserIntegrity(lockedUser);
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
        support.resignUserRow(lockedUser);
        support.userRepo().saveAndFlush(lockedUser);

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
     * 责任：登录成功后清零历史失败计数与过期锁定时间、重签用户行 HMAC 并写入登录成功安全日志。
     *
     * <p>GRASP：信息专家（Information Expert）。每次修改 {@code sys_user} 受保护列均同步更新 {@code integrity_mac}。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearFailedAttemptsOnSuccess(UserEntity user, String systemCode) {
        if (user.getFailedLoginCount() != 0 || user.getLockedUntil() != null) {
            UserEntity lockedUser = support.userRepo().findByIdForUpdate(user.getId()).orElseThrow();
            support.verifyUserIntegrity(lockedUser);
            lockedUser.setFailedLoginCount(0);
            lockedUser.setLockedUntil(null);
            support.resignUserRow(lockedUser);
            support.userRepo().saveAndFlush(lockedUser);
            support.evictCacheAfterCommit(ServletJpaAndSpringCacheConfig.CACHE_USER_LOOKUP, lockedUser.getSubject());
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
     * 责任：记录认证与会话相关的安全事件至 Spring Data MongoDB {@code rbac_security_logs} 集合。
     *
     * <p>GRASP：间接（Indirection）。统一封装 {@code traceId} 与当前范式标识的采集。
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
