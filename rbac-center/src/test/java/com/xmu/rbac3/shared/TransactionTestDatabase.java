package com.xmu.rbac3.shared;

import java.sql.DriverManager;
import java.sql.SQLException;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Overrides the in-memory datasource only for explicit runs against preinitialized, local MySQL test schemas. */
public final class TransactionTestDatabase {

    private static final String USER = "ooad_tx_test";

    private TransactionTestDatabase() {}

    public static void useLocalMySqlIfRequested(DynamicPropertyRegistry registry, String database) {
        String configuredPort = System.getenv("OOAD_MYSQL_TEST_PORT");
        if (configuredPort == null) {
            return;
        }
        int port = Integer.parseInt(configuredPort);
        String password = System.getenv("OOAD_MYSQL_TEST_PASSWORD");
        if (port < 1 || port > 65535 || password == null || password.isBlank()) {
            throw new IllegalStateException("Set the local MySQL test port and the dedicated test user's password.");
        }
        String url = "jdbc:mysql://127.0.0.1:" + port + "/" + database
                + "?connectionTimeZone=UTC&sslMode=DISABLED&allowPublicKeyRetrieval=true&connectTimeout=5000";
        requireFreshMySqlSchema(url, password, database);
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.sql.init.mode", () -> "never");
    }

    private static void requireFreshMySqlSchema(String url, String password, String database) {
        try (var connection = DriverManager.getConnection(url, USER, password);
                var statement = connection.createStatement();
                var result = statement.executeQuery("""
                        SELECT VERSION(), (SELECT COUNT(*) FROM sys_user),
                            (SELECT COUNT(*) FROM information_schema.tables
                                WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND engine <> 'InnoDB')
                        """)) {
            if (!result.next() || !result.getString(1).startsWith("8.0.")
                    || result.getLong(2) != 0 || result.getLong(3) != 0) {
                throw new IllegalStateException("Expected a fresh MySQL 8.0 InnoDB test schema: " + database);
            }
        } catch (SQLException error) {
            throw new IllegalStateException("Initialize the dedicated MySQL test schema before running: " + database, error);
        }
    }
}
