package com.finledger.payment.exception;

public class AccountNotFoundException extends RuntimeException {

    public AccountNotFoundException() {
        super("Account was not found");
    }
}
