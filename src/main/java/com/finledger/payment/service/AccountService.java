package com.finledger.payment.service;

import com.finledger.payment.dto.AccountResponse;
import com.finledger.payment.exception.AccountNotFoundException;
import com.finledger.payment.mapper.AccountMapper;
import com.finledger.payment.repository.AccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class AccountService {

    private final AccountRepository accounts;
    private final AccountMapper mapper;

    public AccountService(AccountRepository accounts, AccountMapper mapper) {
        this.accounts = accounts;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public List<AccountResponse> listAccounts() {
        return accounts.findAllByOrderByAccountNumberAsc().stream().map(mapper::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public AccountResponse getAccount(UUID accountId) {
        return mapper.toResponse(accounts.findById(accountId).orElseThrow(AccountNotFoundException::new));
    }
}
