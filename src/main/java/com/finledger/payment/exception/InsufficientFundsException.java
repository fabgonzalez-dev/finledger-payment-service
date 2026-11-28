package com.finledger.payment.exception;

public class InsufficientFundsException extends RuntimeException {

    public InsufficientFundsException() {
        super("Account has insufficient funds");
    }
}
