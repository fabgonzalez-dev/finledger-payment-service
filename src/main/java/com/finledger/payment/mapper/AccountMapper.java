package com.finledger.payment.mapper;

import com.finledger.payment.domain.Account;
import com.finledger.payment.dto.AccountResponse;
import org.springframework.stereotype.Component;

@Component
public class AccountMapper {

    public AccountResponse toResponse(Account account) {
        return new AccountResponse(account.getId(), account.getAccountNumber(), account.getCustomerName(),
                account.getBalance(), account.getCurrency(), account.getStatus());
    }
}
