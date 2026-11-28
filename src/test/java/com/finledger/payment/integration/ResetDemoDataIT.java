package com.finledger.payment.integration;

import com.finledger.payment.support.PostgresTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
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
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ResetDemoDataIT {

    private static final UUID OTHER_ACCOUNT_ID = UUID.fromString("90000000-0000-4000-8000-000000000001");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void restoreDemoBeforeScenario() throws Exception {
        PostgresTestSupport.resetDemoData(dataSource, true);
    }

    @AfterEach
    void removeAdditionalScenarioData() throws Exception {
        jdbc.update("DELETE FROM payments WHERE account_id = ?", OTHER_ACCOUNT_ID);
        jdbc.update("DELETE FROM accounts WHERE id = ?", OTHER_ACCOUNT_ID);
        PostgresTestSupport.resetDemoData(dataSource, true);
    }

    @Test
    void restoresDemoStateRepeatedlyAndPreservesOtherAccountsAndPayments() throws Exception {
        jdbc.update("UPDATE accounts SET balance = 750.00, status = 'FROZEN' WHERE id = ?", PRIMARY_ACCOUNT_ID);
        insertOtherAccount("ACC-OTHER");
        insertPayment(PRIMARY_ACCOUNT_ID, "PAY-RESET-DEMO");
        insertPayment(OTHER_ACCOUNT_ID, "PAY-RESET-OTHER");

        PostgresTestSupport.resetDemoData(dataSource, true);
        PostgresTestSupport.resetDemoData(dataSource, true);

        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                PRIMARY_ACCOUNT_ID)).isEqualByComparingTo("1000.00");
        assertThat(jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class,
                PRIMARY_ACCOUNT_ID)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                OTHER_ACCOUNT_ID)).isEqualByComparingTo("432.10");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM accounts", Long.class)).isEqualTo(6);
        assertThat(jdbc.queryForList("SELECT payment_reference FROM payments", String.class))
                .containsExactly("PAY-RESET-OTHER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Long.class))
                .isEqualTo(3);
    }

    @Test
    void rejectsResetWithoutExplicitOptInAndLeavesDataUnchanged() {
        jdbc.update("UPDATE accounts SET balance = 901.00 WHERE id = ?", PRIMARY_ACCOUNT_ID);

        assertThatThrownBy(() -> PostgresTestSupport.resetDemoData(dataSource, false))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("requires finledger.allow_demo_reset=on");

        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                PRIMARY_ACCOUNT_ID)).isEqualByComparingTo("901.00");
    }

    @Test
    void rollsBackTheWholeResetWhenAnAccountIdentityConflicts() {
        jdbc.update("DELETE FROM accounts WHERE account_number = 'ACC-1005'");
        insertOtherAccount("ACC-1005");
        jdbc.update("UPDATE accounts SET balance = 901.00 WHERE id = ?", PRIMARY_ACCOUNT_ID);
        insertPayment(PRIMARY_ACCOUNT_ID, "PAY-RESET-ROLLBACK");

        assertThatThrownBy(() -> PostgresTestSupport.resetDemoData(dataSource, true))
                .isInstanceOf(SQLException.class);

        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                PRIMARY_ACCOUNT_ID)).isEqualByComparingTo("901.00");
        assertThat(jdbc.queryForList("SELECT payment_reference FROM payments", String.class))
                .containsExactly("PAY-RESET-ROLLBACK");
    }

    private void insertOtherAccount(String accountNumber) {
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_name, balance, currency, status)
                VALUES (?, ?, 'Synthetic additional account', 432.10, 'USD', 'ACTIVE')
                """, OTHER_ACCOUNT_ID, accountNumber);
    }

    private void insertPayment(UUID accountId, String reference) {
        jdbc.update("""
                INSERT INTO payments (id, account_id, payment_reference, idempotency_key, amount, currency, status)
                VALUES (?, ?, ?, 'reset-scenario', 1.00, 'USD', 'COMPLETED')
                """, UUID.randomUUID(), accountId, reference);
    }
}
