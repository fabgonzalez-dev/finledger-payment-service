package com.finledger.payment.integration;

import com.finledger.payment.support.PostgresTestSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.UUID;

import static com.finledger.payment.support.PostgresTestSupport.PRIMARY_ACCOUNT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@ActiveProfiles("schema-test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SchemaMigrationIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void clearIsolatedDatabase() {
        jdbc.update("DELETE FROM payments");
        jdbc.update("DELETE FROM accounts");
    }

    @Test
    void migratesSchemaWithoutDemoDataAndCanRunAgain() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isZero();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
    }

    @Test
    void rejectsNegativeAccountBalances() {
        assertThatThrownBy(() -> insertAccount("-0.01", "USD", "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsUnsupportedAccountStateAndCurrencyShape() {
        assertThatThrownBy(() -> insertAccount("1000.00", "USD", "UNKNOWN"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertAccount("1000.00", "usd", "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsNonpositivePaymentsAndBlankKeys() {
        insertAccount("1000.00", "USD", "ACTIVE");
        assertThatThrownBy(() -> insertPayment(PRIMARY_ACCOUNT_ID, "0.00", "PAY-ZERO", "key"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertPayment(PRIMARY_ACCOUNT_ID, "-1.00", "PAY-NEGATIVE", "key"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertPayment(PRIMARY_ACCOUNT_ID, "1.00", "PAY-BLANK", "   "))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void requiresAnExistingAccountForPayments() {
        assertThatThrownBy(() -> insertPayment(UUID.randomUUID(), "1.00", "PAY-MISSING", "key"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void keepsPaymentReferencesUniqueAndAccountKeysNonUnique() {
        insertAccount("1000.00", "USD", "ACTIVE");
        insertPayment(PRIMARY_ACCOUNT_ID, "1.00", "PAY-SCHEMA-1", "same-key");
        insertPayment(PRIMARY_ACCOUNT_ID, "1.00", "PAY-SCHEMA-2", "same-key");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments WHERE account_id = ? AND idempotency_key = ?",
                Long.class, PRIMARY_ACCOUNT_ID, "same-key")).isEqualTo(2);
        assertThatThrownBy(() -> insertPayment(PRIMARY_ACCOUNT_ID, "1.00", "PAY-SCHEMA-2", "another-key"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refusesDemoResetWithoutTheDemoSeedMigration() {
        assertThatThrownBy(() -> PostgresTestSupport.resetDemoData(dataSource, true))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("requires the local demo seed migration");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts", Long.class)).isZero();
    }

    private void insertAccount(String balance, String currency, String status) {
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_name, balance, currency, status)
                VALUES (?, 'ACC-SCHEMA', 'Synthetic schema account', ?, ?, ?)
                """, PRIMARY_ACCOUNT_ID, new BigDecimal(balance), currency, status);
    }

    private void insertPayment(UUID accountId, String amount, String reference, String key) {
        jdbc.update("""
                INSERT INTO payments (id, account_id, payment_reference, idempotency_key, amount, currency, status)
                VALUES (?, ?, ?, ?, ?, 'USD', 'COMPLETED')
                """, UUID.randomUUID(), accountId, reference, key, new BigDecimal(amount));
    }
}
