package com.finledger.payment.integration;

import com.finledger.payment.dto.PaymentRequest;
import com.finledger.payment.exception.InsufficientFundsException;
import com.finledger.payment.repository.AccountRepository;
import com.finledger.payment.service.PaymentService;
import com.finledger.payment.support.PostgresTestSupport;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.finledger.payment.support.PostgresTestSupport.PRIMARY_ACCOUNT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PaymentTransactionIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private PaymentService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactions;

    @BeforeEach
    void resetIsolatedDemo() throws Exception {
        PostgresTestSupport.resetDemoData(dataSource, true);
    }

    @Test
    void persistenceFailureRollsBackBothDebitAndPayment() {
        jdbc.execute("""
                ALTER TABLE payments ADD CONSTRAINT ck_test_reject_payment
                CHECK (description IS DISTINCT FROM 'force-persistence-rollback')
                """);
        try {
            assertThatThrownBy(() -> service.processPayment(request("250.00", "force-persistence-rollback"), "rollback"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertState("1000.00", 0);
        } finally {
            jdbc.execute("ALTER TABLE payments DROP CONSTRAINT ck_test_reject_payment");
        }
    }

    @Test
    void conditionalDebitClearsPreloadedAccountStateBeforeFurtherFlushes() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var preloaded = accounts.findById(PRIMARY_ACCOUNT_ID).orElseThrow();
            service.processPayment(request("250.00", "Invoice"), "clear-context");
            assertThat(entityManager.contains(preloaded)).isFalse();
            entityManager.flush();
        });
        assertState("750.00", 1);
    }

    @ParameterizedTest
    @CsvSource({"250.00, 2, 500.00", "750.00, 1, 250.00"})
    void distinctKeysPreserveBalancesAndDoNotOverspend(String amount, int expectedSuccesses, String balance)
            throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> attempt("distinct-1", amount, ready, start));
            var second = executor.submit(() -> attempt("distinct-2", amount, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(results.stream().filter(result -> result.failure() == null).count()).isEqualTo(expectedSuccesses);
            assertThat(results.stream().map(Attempt::failure).filter(failure -> failure != null).toList())
                    .allSatisfy(failure -> assertThat(failure).isInstanceOf(InsufficientFundsException.class));
            assertState(balance, expectedSuccesses);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Attempt attempt(String key, String amount, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for distinct-payment start");
        }
        try {
            var result = service.processPayment(request(amount, "Invoice"), key);
            assertThat(result.created()).isTrue();
            return new Attempt(null);
        } catch (RuntimeException failure) {
            return new Attempt(failure);
        }
    }

    private void assertState(String balance, long count) {
        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                PRIMARY_ACCOUNT_ID)).isEqualByComparingTo(balance);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isEqualTo(count);
    }

    private PaymentRequest request(String amount, String description) {
        return new PaymentRequest(PRIMARY_ACCOUNT_ID, new BigDecimal(amount), "USD", description);
    }

    private record Attempt(RuntimeException failure) {
    }
}
