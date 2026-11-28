package com.finledger.payment.exception;

public class InvalidAccountStateException extends RuntimeException {

    public InvalidAccountStateException() {
        this("Account is not active");
    }

    public InvalidAccountStateException(String message) {
        super(message);
    }
}
