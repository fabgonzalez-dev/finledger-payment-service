package com.finledger.payment.service;

import com.finledger.payment.dto.PageResponse;
import com.finledger.payment.dto.PaymentResponse;
import com.finledger.payment.dto.PaymentRequest;
import com.finledger.payment.dto.ApiErrorResponse;
import com.finledger.payment.domain.Account;
import com.finledger.payment.domain.AccountStatus;
import com.finledger.payment.domain.Payment;
import com.finledger.payment.domain.PaymentStatus;
import com.finledger.payment.exception.AccountNotFoundException;
import com.finledger.payment.exception.InvalidPaginationException;
import com.finledger.payment.exception.PaymentNotFoundException;
import com.finledger.payment.exception.CurrencyMismatchException;
import com.finledger.payment.exception.IdempotencyConflictException;
import com.finledger.payment.exception.InsufficientFundsException;
import com.finledger.payment.exception.InvalidAccountStateException;
import com.finledger.payment.exception.InvalidPaymentRequestException;
import com.finledger.payment.mapper.PaymentMapper;
import com.finledger.payment.repository.AccountRepository;
import com.finledger.payment.repository.PaymentRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;

@Service
public class PaymentService {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository payments;
    private final AccountRepository accounts;
    private final PaymentMapper mapper;
    private final Validator validator;

    public PaymentService(PaymentRepository payments, AccountRepository accounts, PaymentMapper mapper,
                          Validator validator) {
        this.payments = payments;
        this.accounts = accounts;
        this.mapper = mapper;
        this.validator = validator;
    }

    @Transactional
    public ProcessingResult processPayment(PaymentRequest request, String key) {
        validateRequest(request, key);
        LOG.info("Payment request received for account {}", request.accountId());
        BigDecimal amount = request.amount().setScale(2, RoundingMode.UNNECESSARY);
        LOG.debug("Checking prior payment for account {}", request.accountId());
        var existing = payments.findByAccount_IdAndIdempotencyKey(request.accountId(), key);
        if (existing.isPresent()) {
            Payment payment = existing.get();
            LOG.info("Existing payment {} found for account {}", payment.getId(), request.accountId());
            if (payment.getAmount().compareTo(amount) != 0
                    || !payment.getCurrency().equals(request.currency())
                    || !Objects.equals(payment.getDescription(), request.description())) {
                LOG.warn("Conflicting payment retry for account {}", request.accountId());
                throw new IdempotencyConflictException();
            }
            return new ProcessingResult(mapper.toResponse(payment), false);
        }

        Account account = accounts.findById(request.accountId()).orElseThrow(AccountNotFoundException::new);
        validateAccount(account, amount, request.currency());
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (accounts.debitIfEligible(request.accountId(), amount, request.currency(), now) != 1) {
            Account current = accounts.findById(request.accountId()).orElseThrow(AccountNotFoundException::new);
            validateAccount(current, amount, request.currency());
            throw new InvalidAccountStateException("Account eligibility changed before payment could be applied");
        }
        Payment payment = new Payment(UUID.randomUUID(), accounts.getReferenceById(request.accountId()),
                "PAY-" + UUID.randomUUID(), key, amount, request.currency(), request.description(),
                PaymentStatus.COMPLETED, now, now);
        Payment saved = payments.saveAndFlush(payment);
        LOG.debug("Payment {} persisted for account {}", saved.getId(), request.accountId());
        return new ProcessingResult(mapper.toResponse(saved), true);
    }

    private void validateRequest(PaymentRequest request, String key) {
        var errors = new ArrayList<ApiErrorResponse.FieldError>();
        if (request == null) {
            errors.add(new ApiErrorResponse.FieldError("request", "request is required"));
        } else {
            validator.validate(request).forEach(violation -> errors.add(new ApiErrorResponse.FieldError(
                    violation.getPropertyPath().toString(), violation.getMessage())));
        }
        if (key == null || key.isBlank() || key.length() > 128) {
            errors.add(new ApiErrorResponse.FieldError("Idempotency-Key", "key must be nonblank and at most 128 characters"));
        }
        if (!errors.isEmpty()) {
            errors.sort(Comparator.comparing(ApiErrorResponse.FieldError::field)
                    .thenComparing(ApiErrorResponse.FieldError::message));
            LOG.warn("Invalid payment request");
            throw new InvalidPaymentRequestException(errors);
        }
    }

    private void validateAccount(Account account, BigDecimal amount, String currency) {
        if (account.getStatus() != AccountStatus.ACTIVE) {
            LOG.warn("Payment rejected for account {}: INVALID_ACCOUNT_STATE", account.getId());
            throw new InvalidAccountStateException();
        }
        if (!account.getCurrency().equals(currency)) {
            LOG.warn("Payment rejected for account {}: CURRENCY_MISMATCH", account.getId());
            throw new CurrencyMismatchException();
        }
        if (account.getBalance().compareTo(amount) < 0) {
            LOG.warn("Payment rejected for account {}: INSUFFICIENT_FUNDS", account.getId());
            throw new InsufficientFundsException();
        }
    }

    public record ProcessingResult(PaymentResponse payment, boolean created) {
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPayment(UUID paymentId) {
        return mapper.toResponse(payments.findById(paymentId).orElseThrow(PaymentNotFoundException::new));
    }

    @Transactional(readOnly = true)
    public PageResponse<PaymentResponse> listForAccount(UUID accountId, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new InvalidPaginationException(
                    "page must be nonnegative, size must be 1 to 100, and the offset must fit a 32-bit integer");
        }
        if (!accounts.existsById(accountId)) {
            throw new AccountNotFoundException();
        }
        var result = payments.findByAccount_Id(accountId,
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id")));
        return new PageResponse<>(result.getContent().stream().map(mapper::toResponse).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }
}
