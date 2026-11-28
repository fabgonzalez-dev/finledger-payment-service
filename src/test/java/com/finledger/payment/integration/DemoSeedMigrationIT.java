package com.finledger.payment.integration;

import com.finledger.payment.support.PostgresTestSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DemoSeedMigrationIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @Test
    void seedsExactlyFiveDeterministicAccountsAndNoPayments() {
        var actual = jdbc.query("""
                SELECT id, account_number, customer_name, balance, currency, status
                FROM accounts ORDER BY account_number
                """, (rs, row) -> new SeedAccount(rs.getObject("id", UUID.class), rs.getString("account_number"),
                rs.getString("customer_name"), rs.getBigDecimal("balance"), rs.getString("currency"),
                rs.getString("status")));
        assertThat(actual).containsExactly(
                account(1, "Alex Morgan", "1000.00", "USD", "ACTIVE"),
                account(2, "Jordan Miller", "5000.00", "USD", "ACTIVE"),
                account(3, "Taylor Reed", "125.00", "USD", "ACTIVE"),
                account(4, "Casey Parker", "2500.00", "USD", "FROZEN"),
                account(5, "Morgan Ellis", "1500.00", "EUR", "ACTIVE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isZero();
    }

    @Test
    void appliesTheDemoMigrationOnce() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2", "3");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts", Long.class)).isEqualTo(5);
    }

    private SeedAccount account(int number, String name, String balance, String currency, String status) {
        return new SeedAccount(UUID.fromString("10000000-0000-4000-8000-00000000000" + number),
                "ACC-100" + number, name, new BigDecimal(balance), currency, status);
    }

    private record SeedAccount(UUID id, String number, String name, BigDecimal balance, String currency, String status) {
    }
}
