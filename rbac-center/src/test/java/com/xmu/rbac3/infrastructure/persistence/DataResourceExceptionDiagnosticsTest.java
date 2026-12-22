package com.xmu.rbac3.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.xmu.rbac3.api.common.DataResourceExceptionDiagnostics;
import com.xmu.rbac3.service.port.error.BusinessErrorCode;
import io.r2dbc.spi.R2dbcNonTransientResourceException;
import java.io.IOException;
import java.sql.SQLException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.dao.NonTransientDataAccessResourceException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

class DataResourceExceptionDiagnosticsTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    void classifiesConnectivitySeparatelyFromDataConflicts(String scenario, Throwable failure, boolean unavailable) {
        assertThat(DataResourceExceptionDiagnostics.isDataResourceFailure(failure)).isEqualTo(unavailable);
    }

    private static Stream<Arguments> failures() {
        return Stream.of(
                Arguments.of("无异常", null, false),
                Arguments.of("并发冲突即使包装 I/O 错误也保留原分类",
                        new ConcurrencyFailureException("version", new IOException("io")), false),
                Arguments.of("数据库完整性冲突", new DataIntegrityViolationException("unique"), false),
                Arguments.of("数据库连接不可用", new NonTransientDataAccessResourceException("lost"), true),
                Arguments.of("可恢复的数据库故障", new RecoverableDataAccessException("lost"), true),
                Arguments.of("暂时取不到资源", new TransientDataAccessResourceException("busy"), true),
                Arguments.of("无法建立事务", new CannotCreateTransactionException("unavailable"), true),
                Arguments.of("R2DBC 直接报错", resourceFailure("08006", 1042), true),
                Arguments.of("普通异常包装 R2DBC", new IllegalStateException(resourceFailure("08006", 1042)), true),
                Arguments.of("普通异常与底层驱动无关", new IllegalArgumentException("bad input"), false),
                Arguments.of("Spring 事务包装 JDBC", new TransactionSystemException("transaction",
                        new SQLException("dead connection", "08006", 1042)), true),
                Arguments.of("Spring 事务包装 I/O", new TransactionSystemException("transaction",
                        new IOException("socket reset")), true),
                Arguments.of("Spring 事务包装 R2DBC", new TransactionSystemException("transaction",
                        resourceFailure("08006", 1042)), true),
                Arguments.of("Spring 数据异常包装超时", new InvalidDataAccessResourceUsageException("statement",
                        new TimeoutException()), true),
                Arguments.of("Spring 数据异常包装链接重置", new InvalidDataAccessResourceUsageException("statement",
                        new IllegalStateException("Connection reset by peer")), true),
                Arguments.of("Spring 数据异常包装连接关闭", new InvalidDataAccessResourceUsageException("statement",
                        new IllegalStateException("connection unexpectedly closed")), true),
                Arguments.of("Spring 数据异常包装驱动队列信号", new InvalidDataAccessResourceUsageException("statement",
                        new IllegalStateException("FAIL_NON_SERIALIZED")), true),
                Arguments.of("Spring 数据异常包装普通 SQL 使用错误",
                        new InvalidDataAccessResourceUsageException("bad syntax"), false));
    }

    @ParameterizedTest
    @MethodSource("driverDiagnostics")
    void reportsDriverTypeSqlStateAndVendorCode(Throwable failure, String className, String state, int vendorCode) {
        var info = DataResourceExceptionDiagnostics.inspectDriverFailure(failure);
        assertThat(info.driverSimpleName()).isEqualTo(className);
        assertThat(info.sqlState()).isEqualTo(state);
        assertThat(info.vendorErrorCode()).isEqualTo(vendorCode);
    }

    private static Stream<Arguments> driverDiagnostics() {
        return Stream.of(
                Arguments.of(null, "UnknownException", "N/A", 0),
                Arguments.of(new IllegalStateException(new IOException("socket")), "IOException", "N/A", 0),
                Arguments.of(new IllegalStateException(new SQLException("down", "08006", 1042)),
                        "SQLException", "08006", 1042),
                Arguments.of(new SQLException("missing state"), "SQLException", "N/A", 0),
                Arguments.of(new SQLException("blank state", " ", 0), "SQLException", "N/A", 0),
                Arguments.of(resourceFailure("08001", 11), "R2dbcNonTransientResourceException", "08001", 11),
                Arguments.of(resourceFailure(null, 0), "R2dbcNonTransientResourceException", "N/A", 0),
                Arguments.of(resourceFailure(" ", 0), "R2dbcNonTransientResourceException", "N/A", 0));
    }

    @Test
    void recordsTraceAndDriverDetailsWhileReturningStableErrorCode() {
        Logger logger = (Logger) LoggerFactory.getLogger(getClass());
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        try {
            var result = DataResourceExceptionDiagnostics.logAndResolveErrorCode(
                    logger, "servlet-mvc", "trace-503", new SQLException("socket lost", "08006", 1042));
            assertThat(result).isEqualTo(BusinessErrorCode.AUTHORIZATION_STATE_UNAVAILABLE);
            assertThat(captured.list).singleElement().satisfies(event ->
                    assertThat(event.getFormattedMessage()).contains("trace-503", "SQLException", "08006", "1042"));
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    private static R2dbcNonTransientResourceException resourceFailure(String state, int vendorCode) {
        return new R2dbcNonTransientResourceException("connection unavailable", state, vendorCode);
    }
}
