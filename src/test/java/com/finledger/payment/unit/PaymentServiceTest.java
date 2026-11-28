package com.finledger.payment.unit;

import com.finledger.payment.domain.Account;
import com.finledger.payment.domain.AccountStatus;
import com.finledger.payment.domain.Payment;
import com.finledger.payment.domain.PaymentStatus;
import com.finledger.payment.dto.PaymentRequest;
import com.finledger.payment.exception.AccountNotFoundException;
import com.finledger.payment.exception.CurrencyMismatchException;
import com.finledger.payment.exception.IdempotencyConflictException;
import com.finledger.payment.exception.InsufficientFundsException;
import com.finledger.payment.exception.InvalidAccountStateException;
import com.finledger.payment.exception.InvalidPaymentRequestException;
import com.finledger.payment.mapper.PaymentMapper;
import com.finledger.payment.repository.AccountRepository;
import com.finledger.payment.repository.PaymentRepository;
import com.finledger.payment.service.PaymentService;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static com.finledger.payment.support.PostgresTestSupport.PRIMARY_ACCOUNT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final Instant TIME = Instant.parse("2026-11-27T18:00:00Z");
    private static ValidatorFactory validation;

    @Mock
    private AccountRepository accounts;

    @Mock
    private PaymentRepository payments;

    private PaymentService service;

    @BeforeAll
    static void createValidator() {
        validation = Validation.buildDefaultValidatorFactory();
    }

    @AfterAll
    static void closeValidator() {
        validation.close();
    }

    @BeforeEach
    void createService() {
        service = new PaymentService(payments, accounts, new PaymentMapper(), validation.getValidator());
    }

    @Test
    void createsPaymentWithCanonicalMoneyAndIndependentIdentity() {
        Account account = account("1000.00", "USD", AccountStatus.ACTIVE);
        when(accounts.findById(PRIMARY_ACCOUNT_ID)).thenReturn(Optional.of(account));
        when(accounts.debitIfEligible(eq(PRIMARY_ACCOUNT_ID), eq(new BigDecimal("250.00")), eq("USD"), any()))
                .thenReturn(1);
        when(accounts.getReferenceById(PRIMARY_ACCOUNT_ID)).thenReturn(account);
        when(payments.saveAndFlush(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var result = service.processPayment(request("250.0", "USD", "Invoice"), "key");

        assertThat(result.created()).isTrue();
        assertThat(result.payment().amount()).isEqualTo(new BigDecimal("250.00"));
        assertThat(result.payment().paymentId()).isNotNull();
        assertThat(result.payment().paymentReference()).startsWith("PAY-");
        assertThat(result.payment().createdAt().getNano() % 1000).isZero();
        verify(payments).saveAndFlush(any(Payment.class));
    }

    @Test
    void replaysNumericallyEqualMoneyWithoutRecheckingCurrentAccountEligibility() {
        Account account = account("0.00", "USD", AccountStatus.FROZEN);
        Payment original = new Payment(UUID.randomUUID(), account, "PAY-ORIGINAL", "key",
                new BigDecimal("250.00"), "USD", "Invoice", PaymentStatus.COMPLETED, TIME, TIME);
        when(payments.findByAccount_IdAndIdempotencyKey(PRIMARY_ACCOUNT_ID, "key"))
                .thenReturn(Optional.of(original));

        var result = service.processPayment(request("250", "USD", "Invoice"), "key");

        assertThat(result.created()).isFalse();
        assertThat(result.payment().paymentId()).isEqualTo(original.getId());
        assertThat(result.payment().createdAt()).isEqualTo(TIME);
        verifyNoInteractions(accounts);
        verify(payments, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @MethodSource("conflictingRequests")
    void conflictingReuseNeverDebits(PaymentRequest request) {
        Payment original = new Payment(UUID.randomUUID(), account("1000.00", "USD", AccountStatus.ACTIVE),
                "PAY-ORIGINAL", "key", new BigDecimal("250.00"), "USD", "Invoice",
                PaymentStatus.COMPLETED, TIME, TIME);
        when(payments.findByAccount_IdAndIdempotencyKey(PRIMARY_ACCOUNT_ID, "key"))
                .thenReturn(Optional.of(original));

        assertThatThrownBy(() -> service.processPayment(request, "key"))
                .isInstanceOf(IdempotencyConflictException.class);
        verifyNoInteractions(accounts);
        verify(payments, never()).saveAndFlush(any());
    }

    @Test
    void rejectsMissingAccounts() {
        assertThatThrownBy(() -> service.processPayment(request("250", "USD", "Invoice"), "key"))
                .isInstanceOf(AccountNotFoundException.class);
        verify(payments, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"FROZEN", "CLOSED"})
    void rejectsInactiveAccounts(AccountStatus status) {
        when(accounts.findById(PRIMARY_ACCOUNT_ID)).thenReturn(Optional.of(account("1000.00", "USD", status)));
        assertThatThrownBy(() -> service.processPayment(request("250", "USD", "Invoice"), "key"))
                .isInstanceOf(InvalidAccountStateException.class);
        verify(accounts, never()).debitIfEligible(any(), any(), any(), any());
    }

    @Test
    void rejectsCurrencyMismatch() {
        when(accounts.findById(PRIMARY_ACCOUNT_ID))
                .thenReturn(Optional.of(account("1000.00", "EUR", AccountStatus.ACTIVE)));
        assertThatThrownBy(() -> service.processPayment(request("250", "USD", "Invoice"), "key"))
                .isInstanceOf(CurrencyMismatchException.class);
        verify(accounts, never()).debitIfEligible(any(), any(), any(), any());
    }

    @Test
    void rejectsInsufficientFunds() {
        when(accounts.findById(PRIMARY_ACCOUNT_ID))
                .thenReturn(Optional.of(account("125.00", "USD", AccountStatus.ACTIVE)));
        assertThatThrownBy(() -> service.processPayment(request("250", "USD", "Invoice"), "key"))
                .isInstanceOf(InsufficientFundsException.class);
        verify(accounts, never()).debitIfEligible(any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "250.000", "0.001", "100000000000000000.00"})
    void validatesMoneyBeforeAnyRepositoryAccess(String amount) {
        assertThatThrownBy(() -> service.processPayment(request(amount, "USD", "Invoice"), "key"))
                .isInstanceOf(InvalidPaymentRequestException.class);
        verifyNoInteractions(accounts, payments);
    }

    @ParameterizedTest
    @MethodSource("invalidKeys")
    void validatesKeysBeforeAnyRepositoryAccess(String key) {
        assertThatThrownBy(() -> service.processPayment(request("250", "USD", "Invoice"), key))
                .isInstanceOf(InvalidPaymentRequestException.class);
        verifyNoInteractions(accounts, payments);
    }

    @Test
    void rechecksEligibilityWhenTheConditionalDebitAffectsNoRows() {
        when(accounts.findById(PRIMARY_ACCOUNT_ID))
                .thenReturn(Optional.of(account("1000.00", "USD", AccountStatus.ACTIVE)),
                        Optional.of(account("100.00", "USD", AccountStatus.ACTIVE)));

        assertThatThrownBy(() -> service.processPayment(request("250", "USD", "Invoice"), "key"))
                .isInstanceOf(InsufficientFundsException.class);
        verify(payments, never()).saveAndFlush(any());
    }

    @Test
    void neverCreatesPaymentWhenAConditionalDebitWasNotApplied() {
        when(accounts.findById(PRIMARY_ACCOUNT_ID))
                .thenReturn(Optional.of(account("1000.00", "USD", AccountStatus.ACTIVE)));
        assertThatThrownBy(() -> service.processPayment(request("250", "USD", "Invoice"), "key"))
                .isInstanceOf(InvalidAccountStateException.class);
        verify(payments, never()).saveAndFlush(any());
    }

    private static Stream<PaymentRequest> conflictingRequests() {
        return Stream.of(request("251", "USD", "Invoice"), request("250", "EUR", "Invoice"),
                request("250", "USD", "Different invoice"));
    }

    private static Stream<String> invalidKeys() {
        return Stream.of(null, "", "   ", "k".repeat(129));
    }

    private static PaymentRequest request(String amount, String currency, String description) {
        return new PaymentRequest(PRIMARY_ACCOUNT_ID, new BigDecimal(amount), currency, description);
    }

    private Account account(String balance, String currency, AccountStatus status) {
        return new Account(PRIMARY_ACCOUNT_ID, "ACC-1001", "Synthetic account", new BigDecimal(balance),
                currency, status, TIME, TIME);
    }
}
