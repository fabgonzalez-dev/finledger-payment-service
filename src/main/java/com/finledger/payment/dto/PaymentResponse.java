package com.finledger.payment.dto;

import com.finledger.payment.domain.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentResponse(UUID paymentId, String paymentReference, UUID accountId, BigDecimal amount,
                              String currency, String description, PaymentStatus status, Instant createdAt) {
}
