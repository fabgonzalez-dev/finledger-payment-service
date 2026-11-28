package com.finledger.payment.exception;

import com.finledger.payment.dto.ApiErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.time.Instant;
import java.util.List;
import java.util.Comparator;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(InvalidPaymentRequestException.class)
    public ResponseEntity<Object> invalidPaymentRequest(InvalidPaymentRequestException exception, WebRequest request) {
        return ResponseEntity.badRequest().body(new ApiErrorResponse(Instant.now(), 400, "INVALID_REQUEST",
                exception.getMessage(), path(request), exception.getFieldErrors()));
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<Object> idempotencyConflict(IdempotencyConflictException exception, WebRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(error(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", exception.getMessage(), request));
    }

    @ExceptionHandler(InsufficientFundsException.class)
    public ResponseEntity<Object> insufficientFunds(InsufficientFundsException exception, WebRequest request) {
        return rejectedPayment("INSUFFICIENT_FUNDS", exception.getMessage(), request);
    }

    @ExceptionHandler(InvalidAccountStateException.class)
    public ResponseEntity<Object> invalidState(InvalidAccountStateException exception, WebRequest request) {
        return rejectedPayment("INVALID_ACCOUNT_STATE", exception.getMessage(), request);
    }

    @ExceptionHandler(CurrencyMismatchException.class)
    public ResponseEntity<Object> currencyMismatch(CurrencyMismatchException exception, WebRequest request) {
        return rejectedPayment("CURRENCY_MISMATCH", exception.getMessage(), request);
    }

    private ResponseEntity<Object> rejectedPayment(String code, String message, WebRequest request) {
        return ResponseEntity.unprocessableEntity()
                .body(error(HttpStatus.UNPROCESSABLE_ENTITY, code, message, request));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        var errors = exception.getBindingResult().getFieldErrors().stream()
                .map(field -> new ApiErrorResponse.FieldError(field.getField(),
                        field.getDefaultMessage() == null ? "Invalid value" : field.getDefaultMessage()))
                .sorted(Comparator.comparing(ApiErrorResponse.FieldError::field)
                        .thenComparing(ApiErrorResponse.FieldError::message)).toList();
        LOG.warn("Request validation failed at {}", path(request));
        return super.handleExceptionInternal(exception, new ApiErrorResponse(Instant.now(), status.value(),
                "INVALID_REQUEST", "Payment request is invalid", path(request), errors), headers, status, request);
    }

    @ExceptionHandler(AccountNotFoundException.class)
    public ResponseEntity<Object> accountNotFound(AccountNotFoundException exception, WebRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(error(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", exception.getMessage(), request));
    }

    @ExceptionHandler(PaymentNotFoundException.class)
    public ResponseEntity<Object> paymentNotFound(PaymentNotFoundException exception, WebRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(error(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", exception.getMessage(), request));
    }

    @ExceptionHandler(InvalidPaginationException.class)
    public ResponseEntity<Object> invalidPagination(InvalidPaginationException exception, WebRequest request) {
        return ResponseEntity.badRequest()
                .body(error(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION", exception.getMessage(), request));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpectedFailure(Exception exception, WebRequest request) {
        LOG.error("Unexpected request failure at {} ({})", path(request), exception.getClass().getSimpleName());
        return ResponseEntity.internalServerError()
                .body(error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected server error", request));
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception exception, Object body, HttpHeaders headers,
                                                              HttpStatusCode status, WebRequest request) {
        String code = switch (status.value()) {
            case 400 -> "INVALID_REQUEST";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            default -> status.is5xxServerError() ? "INTERNAL_ERROR" : "REQUEST_FAILED";
        };
        HttpStatus knownStatus = HttpStatus.resolve(status.value());
        String message = status.is5xxServerError() ? "Unexpected server error"
                : knownStatus == null ? "Request failed" : knownStatus.getReasonPhrase();
        return super.handleExceptionInternal(exception, error(status, code, message, request), headers, status, request);
    }

    private ApiErrorResponse error(HttpStatusCode status, String code, String message, WebRequest request) {
        return new ApiErrorResponse(Instant.now(), status.value(), code, message, path(request), List.of());
    }

    private String path(WebRequest request) {
        return ((ServletWebRequest) request).getRequest().getRequestURI();
    }
}
