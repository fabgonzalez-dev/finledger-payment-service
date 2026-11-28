package com.finledger.payment.exception;

import com.finledger.payment.dto.ApiErrorResponse;

import java.util.List;

public class InvalidPaymentRequestException extends RuntimeException {

    private final List<ApiErrorResponse.FieldError> fieldErrors;

    public InvalidPaymentRequestException(List<ApiErrorResponse.FieldError> fieldErrors) {
        super("Payment request is invalid");
        this.fieldErrors = List.copyOf(fieldErrors);
    }

    public List<ApiErrorResponse.FieldError> getFieldErrors() {
        return fieldErrors;
    }
}
