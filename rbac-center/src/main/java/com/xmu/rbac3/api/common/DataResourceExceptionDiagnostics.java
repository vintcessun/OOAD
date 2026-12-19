package com.xmu.rbac3.api.common;

import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import io.r2dbc.spi.R2dbcException;
import java.io.IOException;
import java.sql.SQLException;
import java.util.IdentityHashMap;
import java.util.Set;
import org.slf4j.Logger;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.NonTransientDataAccessResourceException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionException;
import reactor.pool.PoolAcquirePendingLimitException;

/**
 * 关系数据库（JDBC / R2DBC）与连接池底层资源故障诊断与 {@code 503 AUTHORIZATION_STATE_UNAVAILABLE} 协议映射工具。
 *
 * <p>当 Swarm IPVS 空闲映射回收、TCP 重置（{@code Connection reset by peer} / {@code FAIL_NON_SERIALIZED}）
 * 或连接池获取超时导致数据资源不可用时，统一在服务端记录底层驱动异常类型与 {@code SQLSTATE}，并向调用方返回干净的
 * {@code 503 AUTHORIZATION_STATE_UNAVAILABLE}，避免泄露内部 SQL 或误报为泛化 {@code 500 INTERNAL_ERROR}。
 */
public final class DataResourceExceptionDiagnostics {

    public static final String CLIENT_UNAVAILABLE_MESSAGE = "授权状态存储暂时不可用，请稍后重试";

    /**
     * 私有构造器，禁止实例化静态诊断映射工具类。
     *
     * <p>职责：封闭工具类实例化入口。
     * <p>GRASP：保护变化（Protected Variations）。将底层 JDBC/R2DBC 驱动断连异常统一收敛为稳定协议边界。
     */
    private DataResourceExceptionDiagnostics() {
    }

    /**
     * 提取的底层数据库驱动异常快照（含驱动异常类名、{@code SQLSTATE} 与厂商错误码）。
     *
     * @param driverExceptionType 底层驱动或 I/O 异常完整类名
     * @param driverSimpleName    底层驱动或 I/O 异常简短类名
     * @param sqlState            标准五字符 {@code SQLSTATE}（无则为 {@code "N/A"}）
     * @param vendorErrorCode     数据库厂商错误码（无则为 {@code 0}）
     */
    public record DriverFailureInfo(
            String driverExceptionType,
            String driverSimpleName,
            String sqlState,
            int vendorErrorCode
    ) {
    }

    /**
     * 判断给定异常是否属于数据库连接、会话池或底层网络资源暂不可用故障（排除乐观锁与唯一键等业务数据冲突）。
     *
     * <p>职责：区分基础设施连接/资源故障（应映射 {@code 503 AUTHORIZATION_STATE_UNAVAILABLE}）与乐观锁/约束冲突（{@code 409}）。
     * <p>GRASP：信息专家（Information Expert）与保护变化（Protected Variations）。依据异常继承体系与因果链识别可恢复/非瞬态资源故障。
     *
     * @param throwable 待判定的异常对象
     * @return 属于数据存储连接或资源不可用故障时返回 {@code true}
     */
    public static boolean isDataResourceFailure(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        if (throwable instanceof ConcurrencyFailureException
                || throwable instanceof DataIntegrityViolationException) {
            return false;
        }
        if (throwable instanceof NonTransientDataAccessResourceException
                || throwable instanceof RecoverableDataAccessException
                || throwable instanceof TransientDataAccessException
                || throwable instanceof CannotCreateTransactionException
                || throwable instanceof R2dbcException) {
            return true;
        }
        if (throwable instanceof DataAccessException || throwable instanceof TransactionException) {
            return hasConnectivityCause(throwable);
        }
        return hasR2dbcOrSqlConnectivityCause(throwable);
    }

    /**
     * 遍历异常因果链提取最贴近底层数据库驱动的异常类型、{@code SQLSTATE} 与错误码。
     *
     * <p>职责：从包装后的 Spring {@link DataAccessException} 或 Reactor 异常链中定位真实 {@link R2dbcException}、
     * {@link SQLException} 或底层 {@link IOException}，供服务端故障排查日志精准审计。
     * <p>GRASP：信息专家（Information Expert）。
     *
     * @param throwable 捕获的顶层异常
     * @return 非空的驱动故障诊断信息快照
     */
    public static DriverFailureInfo inspectDriverFailure(Throwable throwable) {
        if (throwable == null) {
            return new DriverFailureInfo("UnknownException", "UnknownException", "N/A", 0);
        }
        Set<Throwable> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable deepest = throwable;
        String sqlState = null;
        int vendorCode = 0;
        Class<?> driverClass = null;

        Throwable cursor = throwable;
        while (cursor != null && visited.add(cursor)) {
            deepest = cursor;
            if (cursor instanceof R2dbcException r2dbcEx) {
                driverClass = r2dbcEx.getClass();
                if (r2dbcEx.getSqlState() != null && !r2dbcEx.getSqlState().isBlank()) {
                    sqlState = r2dbcEx.getSqlState();
                }
                if (r2dbcEx.getErrorCode() != 0) {
                    vendorCode = r2dbcEx.getErrorCode();
                }
            } else if (cursor instanceof SQLException sqlEx) {
                driverClass = sqlEx.getClass();
                if (sqlEx.getSQLState() != null && !sqlEx.getSQLState().isBlank()) {
                    sqlState = sqlEx.getSQLState();
                }
                if (sqlEx.getErrorCode() != 0) {
                    vendorCode = sqlEx.getErrorCode();
                }
            }
            cursor = cursor.getCause();
        }

        Class<?> effectiveClass = driverClass != null ? driverClass : deepest.getClass();
        String resolvedSqlState = (sqlState == null || sqlState.isBlank()) ? "N/A" : sqlState;
        return new DriverFailureInfo(
                effectiveClass.getName(),
                effectiveClass.getSimpleName(),
                resolvedSqlState,
                vendorCode);
    }

    /**
     * 记录包含 {@code traceId}、驱动异常类名、{@code SQLSTATE} 与厂商错误码的服务端结构化错误日志，并返回标准业务错误码。
     *
     * <p>职责：确保每次返回 {@code 503 AUTHORIZATION_STATE_UNAVAILABLE} 时服务端日志均留存完整驱动类型与 {@code SQLSTATE} 证据。
     * <p>GRASP：保护变化（Protected Variations）。
     *
     * @param logger    调用方日志记录器
     * @param plane     运行平面标识（如 {@code fullpower-reactive} 或 {@code servlet-mvc}）
     * @param traceId   当前请求追踪号
     * @param throwable 捕获的数据资源故障异常
     * @return {@link BusinessErrorCode#AUTHORIZATION_STATE_UNAVAILABLE}
     */
    public static BusinessErrorCode logAndResolveErrorCode(
            Logger logger, String plane, String traceId, Throwable throwable) {
        DriverFailureInfo info = inspectDriverFailure(throwable);
        logger.error(
                "Authorization state data resource unavailable [plane={}, traceId={}, driverException={}, sqlState={}, vendorCode={}]: {}",
                plane,
                traceId == null || traceId.isBlank() ? "N/A" : traceId,
                info.driverExceptionType(),
                info.sqlState(),
                info.vendorErrorCode(),
                throwable != null ? throwable.getMessage() : "unknown",
                throwable);
        return BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE;
    }

    /**
     * 检查 Spring 数据访问或事务异常的因果链中是否包含连接断连、超时或驱动 I/O 重置。
     */
    private static boolean hasConnectivityCause(Throwable root) {
        Set<Throwable> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable cursor = root;
        while (cursor != null && visited.add(cursor)) {
            if (cursor instanceof IOException || cursor instanceof R2dbcException || cursor instanceof SQLException) {
                return true;
            }
            String name = cursor.getClass().getName();
            String msg = cursor.getMessage();
            if (name.contains("Connection") || name.contains("Pool") || name.contains("Timeout")
                    || (msg != null && (msg.contains("Connection reset")
                            || msg.contains("unexpectedly closed")
                            || msg.contains("FAIL_NON_SERIALIZED")))) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    /**
     * 检查未包装成 Spring {@link DataAccessException} 的原始异常链中是否直接源自 R2DBC 驱动或连接重置。
     */
    private static boolean hasR2dbcOrSqlConnectivityCause(Throwable root) {
        Set<Throwable> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable cursor = root;
        while (cursor != null && visited.add(cursor)) {
            if (cursor instanceof R2dbcException || cursor instanceof PoolAcquirePendingLimitException) {
                return true;
            }
            String name = cursor.getClass().getName();
            if (name.startsWith("io.asyncer.r2dbc.") || name.startsWith("io.r2dbc.")) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
