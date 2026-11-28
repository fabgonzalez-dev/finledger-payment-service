package com.finledger.payment.support;

import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

public final class PostgresTestSupport {

    public static final UUID PRIMARY_ACCOUNT_ID = UUID.fromString("10000000-0000-4000-8000-000000000001");

    private PostgresTestSupport() {
    }

    public static PostgreSQLContainer<?> newDatabase() {
        return new PostgreSQLContainer<>("postgres:16.16-bookworm")
                .withDatabaseName("finledger_test")
                .withUsername("finledger_test")
                .withPassword("synthetic_test_password");
    }

    public static void resetDemoData(DataSource dataSource, boolean allowReset) throws IOException, SQLException {
        String sql = Files.readString(Path.of("scripts/reset-demo-data.sql"), StandardCharsets.UTF_8);
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            try {
                statement.execute(allowReset
                        ? "SET finledger.allow_demo_reset = 'on'"
                        : "RESET finledger.allow_demo_reset");
                statement.execute(sql);
            } catch (SQLException failure) {
                try {
                    statement.execute("ROLLBACK");
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            } finally {
                statement.execute("RESET finledger.allow_demo_reset");
            }
        }
    }
}
