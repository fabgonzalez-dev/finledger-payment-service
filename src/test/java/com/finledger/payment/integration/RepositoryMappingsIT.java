package com.finledger.payment.integration;

import com.finledger.payment.domain.Account;
import com.finledger.payment.domain.AccountStatus;
import com.finledger.payment.domain.Payment;
import com.finledger.payment.domain.PaymentStatus;
import com.finledger.payment.repository.AccountRepository;
import com.finledger.payment.repository.PaymentRepository;
import com.finledger.payment.support.PostgresTestSupport;
import jakarta.persistence.EntityManager;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.finledger.payment.support.PostgresTestSupport.PRIMARY_ACCOUNT_ID;
import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@ActiveProfiles("test")
@Transactional
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class RepositoryMappingsIT {

    private static final Instant TIME = Instant.parse("2026-11-27T18:10:30.123456Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private PaymentRepository payments;

    @Autowired
    private EntityManager entityManager;

    @Test
    void loadsSeedBalancesCurrenciesStatesAndUtcTimestamps() {
        var result = accounts.findAllByOrderByAccountNumberAsc();
        assertThat(result).extracting(Account::getAccountNumber)
                .containsExactly("ACC-1001", "ACC-1002", "ACC-1003", "ACC-1004", "ACC-1005");
        assertThat(result.getFirst().getId()).isEqualTo(PRIMARY_ACCOUNT_ID);
        assertThat(result.getFirst().getBalance()).isEqualByComparingTo("1000.00");
        assertThat(result.getFirst().getCreatedAt()).isEqualTo(Instant.parse("2026-11-26T00:00:00Z"));
        assertThat(result.get(3).getStatus()).isEqualTo(AccountStatus.FROZEN);
        assertThat(result.get(4).getCurrency()).isEqualTo("EUR");
    }

    @Test
    void persistsAndReloadsAnAccountThroughTheExistingSchema() {
        accounts.saveAndFlush(new Account(id(9), "ACC-MAPPING-9", "Synthetic mapping account",
                new BigDecimal("19.50"), "EUR", AccountStatus.CLOSED, TIME, TIME));
        entityManager.clear();

        Account result = accounts.findById(id(9)).orElseThrow();
        assertThat(result.getBalance()).isEqualByComparingTo("19.50");
        assertThat(result.getCurrency()).isEqualTo("EUR");
        assertThat(result.getStatus()).isEqualTo(AccountStatus.CLOSED);
        assertThat(result.getCreatedAt()).isEqualTo(TIME);
        assertThat(result.getUpdatedAt()).isEqualTo(TIME);
    }

    @Test
    void persistsPaymentMoneyAndNullableDescriptionWithALazyAccountRelationship() {
        Account account = accounts.findById(PRIMARY_ACCOUNT_ID).orElseThrow();
        payments.saveAndFlush(new Payment(id(1), account, "PAY-MAPPING-NULL", "mapping-key",
                new BigDecimal("250.00"), "USD", null, PaymentStatus.COMPLETED, TIME, TIME));
        entityManager.clear();

        Payment result = payments.findById(id(1)).orElseThrow();
        assertThat(result.getAmount()).isEqualByComparingTo("250.00");
        assertThat(result.getCurrency()).isEqualTo("USD");
        assertThat(result.getDescription()).isNull();
        assertThat(result.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(result.getIdempotencyKey()).isEqualTo("mapping-key");
        assertThat(result.getCreatedAt()).isEqualTo(TIME);
        assertThat(result.getUpdatedAt()).isEqualTo(TIME);
        assertThat(Hibernate.isInitialized(result.getAccount())).isFalse();
        assertThat(result.getAccount().getId()).isEqualTo(PRIMARY_ACCOUNT_ID);
        assertThat(result.getAccount().getAccountNumber()).isEqualTo("ACC-1001");
    }

    @Test
    void filtersHistoryByAccountAndOrdersEqualTimestampsByIdAcrossPages() {
        Account primary = accounts.findById(PRIMARY_ACCOUNT_ID).orElseThrow();
        Account other = accounts.findById(UUID.fromString("10000000-0000-4000-8000-000000000002")).orElseThrow();
        payments.saveAllAndFlush(List.of(payment(primary, 1, TIME), payment(primary, 2, TIME),
                payment(primary, 3, TIME.plusSeconds(1)), payment(other, 4, TIME.plusSeconds(2))));
        entityManager.clear();

        var first = payments.findByAccount_Id(PRIMARY_ACCOUNT_ID,
                PageRequest.of(0, 2, Sort.by(Sort.Direction.DESC, "createdAt", "id")));
        var second = payments.findByAccount_Id(PRIMARY_ACCOUNT_ID,
                PageRequest.of(1, 2, Sort.by(Sort.Direction.DESC, "createdAt", "id")));

        assertThat(first.getContent()).extracting(Payment::getId).containsExactly(id(3), id(2));
        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(second.getContent()).extracting(Payment::getId).containsExactly(id(1));
    }

    private Payment payment(Account account, int number, Instant time) {
        return new Payment(id(number), account, "PAY-MAPPING-" + number, "mapping-key-" + number,
                new BigDecimal("250.00"), "USD", "Synthetic mapped payment", PaymentStatus.COMPLETED, time, time);
    }

    private UUID id(int number) {
        return UUID.fromString("40000000-0000-4000-8000-00000000000" + number);
    }
}
