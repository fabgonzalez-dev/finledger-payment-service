package com.finledger.payment.exception;

public class CurrencyMismatchException extends RuntimeException {

    public CurrencyMismatchException() {
        super("Payment currency does not match account currency");
    }
}
