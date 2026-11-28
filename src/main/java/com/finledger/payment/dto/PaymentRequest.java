package com.finledger.payment.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentRequest(
        @NotNull(message = "accountId is required") UUID accountId,
        @NotNull(message = "amount is required")
        @DecimalMin(value = "0", inclusive = false, message = "amount must be positive")
        @Digits(integer = 17, fraction = 2, message = "amount must fit 17 integer and 2 fractional digits")
        BigDecimal amount,
        @NotBlank(message = "currency is required")
        @Pattern(regexp = "[A-Z]{3}", message = "currency must contain exactly three uppercase ASCII letters")
        String currency,
        @Size(max = 255, message = "description must not exceed 255 characters") String description) {
}
