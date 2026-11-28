package com.finledger.payment.diagnostic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finledger.payment.dto.PaymentRequest;
import com.finledger.payment.repository.PaymentRepository;
import com.finledger.payment.service.PaymentService;
import com.finledger.payment.support.PostgresTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.finledger.payment.support.PostgresTestSupport.PRIMARY_ACCOUNT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

@Testcontainers
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(ConcurrentPaymentDiagnosticIT.DiagnosticConfiguration.class)
class ConcurrentPaymentDiagnosticIT {

    private static final String KEY = "diagnostic-concurrent-client-retry";
    private static final Path REPORT = Path.of("target/diagnostic-reports/concurrent-payment-observations.json");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private PaymentService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private LookupGate gate;

    @Autowired
    private ObjectMapper json;

    @Test
    void overlappingIdenticalRetriesMustPersistOnePaymentAndDebitOnce() throws Exception {
        ObservedState initial = readState();
        assertThat(initial.totalPaymentCount()).as("fresh isolated database").isZero();
        assertThat(initial.balance()).as("initial demo balance").isEqualByComparingTo("1000.00");
        var request = new PaymentRequest(PRIMARY_ACCOUNT_ID, new BigDecimal("250.00"), "USD",
                "Synthetic concurrent diagnostic payment");
        var attempts = new ArrayList<Attempt>();
        var harnessErrors = new ArrayList<String>();
        var futures = new ArrayList<Future<Attempt>>();
        var threadNumber = new AtomicInteger();
        var executor = Executors.newFixedThreadPool(2, task -> {
            Thread thread = new Thread(task, "payment-diagnostic-" + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        boolean terminated;
        try {
            futures.add(executor.submit(() -> runAttempt("A", request)));
            futures.add(executor.submit(() -> runAttempt("B", request)));
            for (var future : futures) {
                try {
                    attempts.add(future.get(20, TimeUnit.SECONDS));
                } catch (Exception failure) {
                    harnessErrors.add("Worker completion failed: " + failure.getClass().getSimpleName());
                    if (failure instanceof InterruptedException) {
                        throw failure;
                    }
                }
            }
        } finally {
            futures.stream().filter(future -> !future.isDone()).forEach(future -> future.cancel(true));
            executor.shutdownNow();
            terminated = executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        var lookups = gate.observations.stream().sorted(Comparator.comparing(LookupObservation::threadName)).toList();
        harnessErrors.addAll(gate.errors);
        if (!terminated) {
            harnessErrors.add("Executor did not terminate within five seconds");
        }
        if (lookups.size() != 2 || lookups.stream().anyMatch(lookup -> !lookup.transactionActive() || !lookup.absent())) {
            harnessErrors.add("Expected two real absent lookups inside active transactions");
        }
        if (lookups.stream().map(LookupObservation::backendPid).distinct().count() != 2
                || lookups.stream().map(LookupObservation::transactionId).distinct().count() != 2) {
            harnessErrors.add("Expected distinct PostgreSQL connections and transaction IDs");
        }
        ObservedState observed = readState();
        boolean targetSatisfied = attempts.size() == 2 && attempts.stream().allMatch(Attempt::succeeded)
                && observed.scopedPaymentCount() == 1
                && observed.balance().compareTo(new BigDecimal("750.00")) == 0;
        String outcome = !harnessErrors.isEmpty() ? "HARNESS_ERROR"
                : targetSatisfied ? "TARGET_CRITERIA_SATISFIED" : "TARGET_CRITERIA_FAILED";
        var report = new DiagnosticReport(1, Instant.now(), true, outcome, targetSatisfied,
                "Test-only coordination after real repository lookup; no production timing hooks",
                KEY, request, initial, new ExpectedState(1, new BigDecimal("750.00")), observed,
                List.copyOf(attempts), lookups, terminated, List.copyOf(harnessErrors));
        Files.createDirectories(REPORT.getParent());
        json.writerWithDefaultPrettyPrinter().writeValue(REPORT.toFile(), report);
        System.out.printf("Concurrent payment diagnostic: %s; scoped records=%d; balance=%s; report=%s%n",
                outcome, observed.scopedPaymentCount(), observed.balance(), REPORT.toAbsolutePath());

        assertThat(harnessErrors).as("diagnostic infrastructure; inspect the JSON report").isEmpty();
        assertSoftly(assertions -> {
            assertions.assertThat(attempts).as("two completed requests").hasSize(2);
            assertions.assertThat(attempts).as("request outcomes").allMatch(Attempt::succeeded);
            assertions.assertThat(observed.scopedPaymentCount()).as("one payment per account/key").isEqualTo(1);
            assertions.assertThat(observed.balance()).as("one debit of USD 250")
                    .isEqualByComparingTo("750.00");
        });
    }

    private Attempt runAttempt(String label, PaymentRequest request) {
        Instant started = Instant.now();
        String thread = Thread.currentThread().getName();
        try {
            var result = service.processPayment(request, KEY);
            return new Attempt(label, thread, started, Instant.now(), true, result.created(),
                    result.payment().paymentId(), result.payment().paymentReference(), null);
        } catch (RuntimeException failure) {
            return new Attempt(label, thread, started, Instant.now(), false, null, null, null,
                    new ExceptionInfo(failure.getClass().getName(), failure.getMessage()));
        }
    }

    private ObservedState readState() {
        List<UUID> ids = jdbc.queryForList("""
                SELECT id FROM payments WHERE account_id = ? AND idempotency_key = ? ORDER BY created_at, id
                """, UUID.class, PRIMARY_ACCOUNT_ID, KEY);
        return new ObservedState(ids.size(), jdbc.queryForObject("SELECT count(*) FROM payments", Long.class),
                jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                        PRIMARY_ACCOUNT_ID), ids);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DiagnosticConfiguration {

        @Bean
        LookupGate lookupGate(JdbcTemplate jdbc) {
            return new LookupGate(jdbc);
        }

        @Bean
        @Primary
        PaymentRepository diagnosticPaymentRepository(
                @Qualifier("paymentRepository") PaymentRepository actualRepository, LookupGate gate) {
            return (PaymentRepository) Proxy.newProxyInstance(PaymentRepository.class.getClassLoader(),
                    new Class<?>[]{PaymentRepository.class}, (proxy, method, args) -> {
                        Object result;
                        try {
                            result = method.invoke(actualRepository, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                        if (method.getName().equals("findByAccount_IdAndIdempotencyKey")
                                && PRIMARY_ACCOUNT_ID.equals(args[0]) && KEY.equals(args[1])) {
                            gate.afterLookup(((Optional<?>) result).isEmpty());
                        }
                        return result;
                    });
        }
    }

    static class LookupGate {

        private final JdbcTemplate jdbc;
        private final CyclicBarrier bothLookupsFinished = new CyclicBarrier(2);
        private final ConcurrentLinkedQueue<LookupObservation> observations = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<String> errors = new ConcurrentLinkedQueue<>();

        LookupGate(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        void afterLookup(boolean absent) throws Exception {
            boolean transactionActive = TransactionSynchronizationManager.isActualTransactionActive();
            var observation = jdbc.queryForObject("""
                    SELECT pg_backend_pid() AS backend_pid, pg_current_xact_id()::text AS transaction_id
                    """, (row, number) -> new LookupObservation(Thread.currentThread().getName(), Instant.now(),
                    transactionActive, row.getInt("backend_pid"), row.getString("transaction_id"), absent));
            observations.add(observation);
            try {
                bothLookupsFinished.await(10, TimeUnit.SECONDS);
            } catch (Exception failure) {
                errors.add("Lookup coordination failed: " + failure.getClass().getSimpleName());
                throw failure;
            }
        }
    }

    record ExceptionInfo(String type, String message) {
    }

    record Attempt(String label, String threadName, Instant startedAt, Instant finishedAt, boolean succeeded,
                   Boolean created, UUID paymentId, String paymentReference, ExceptionInfo exception) {
    }

    record LookupObservation(String threadName, Instant observedAt, boolean transactionActive,
                             int backendPid, String transactionId, boolean absent) {
    }

    record ExpectedState(int scopedPaymentCount, BigDecimal balance) {
    }

    record ObservedState(int scopedPaymentCount, long totalPaymentCount, BigDecimal balance, List<UUID> paymentIds) {
    }

    record DiagnosticReport(int schemaVersion, Instant recordedAt, boolean synthetic, String outcome,
                            boolean targetCriteriaSatisfied, String coordination, String idempotencyKey,
                            PaymentRequest request, ObservedState initial, ExpectedState expected, ObservedState observed,
                            List<Attempt> attempts, List<LookupObservation> lookups, boolean executorTerminated,
                            List<String> harnessErrors) {
    }
}
