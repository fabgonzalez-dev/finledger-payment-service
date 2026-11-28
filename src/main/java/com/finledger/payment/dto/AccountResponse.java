package com.finledger.payment.dto;

import com.finledger.payment.domain.AccountStatus;

import java.math.BigDecimal;
import java.util.UUID;

public record AccountResponse(UUID accountId, String accountNumber, String customerName,
                              BigDecimal balance, String currency, AccountStatus status) {
}
