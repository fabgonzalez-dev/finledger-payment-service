package com.finledger.payment.controller;

import com.finledger.payment.dto.PaymentResponse;
import com.finledger.payment.dto.PaymentRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import com.finledger.payment.service.PaymentService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentController.class);

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @GetMapping("/{paymentId}")
    public PaymentResponse getPayment(@PathVariable UUID paymentId) {
        return payments.getPayment(paymentId);
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> processPayment(@Valid @RequestBody PaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var result = payments.processPayment(request, key);
        PaymentResponse payment = result.payment();
        LOG.info("Payment {} {} for account {}", payment.paymentId(),
                result.created() ? "completed" : "replayed", payment.accountId());
        return result.created()
                ? ResponseEntity.created(URI.create("/api/v1/payments/" + payment.paymentId())).body(payment)
                : ResponseEntity.ok(payment);
    }
}
