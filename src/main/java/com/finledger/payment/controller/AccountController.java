package com.finledger.payment.controller;

import com.finledger.payment.dto.AccountResponse;
import com.finledger.payment.dto.PageResponse;
import com.finledger.payment.dto.PaymentResponse;
import com.finledger.payment.service.AccountService;
import com.finledger.payment.service.PaymentService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {

    private final AccountService accounts;
    private final PaymentService payments;

    public AccountController(AccountService accounts, PaymentService payments) {
        this.accounts = accounts;
        this.payments = payments;
    }

    @GetMapping
    public List<AccountResponse> listAccounts() {
        return accounts.listAccounts();
    }

    @GetMapping("/{accountId}")
    public AccountResponse getAccount(@PathVariable UUID accountId) {
        return accounts.getAccount(accountId);
    }

    @GetMapping("/{accountId}/payments")
    public PageResponse<PaymentResponse> listPayments(@PathVariable UUID accountId,
                                                     @RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "20") int size) {
        return payments.listForAccount(accountId, page, size);
    }
}
