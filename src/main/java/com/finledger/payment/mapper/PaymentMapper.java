package com.finledger.payment.mapper;

import com.finledger.payment.domain.Payment;
import com.finledger.payment.dto.PaymentResponse;
import org.springframework.stereotype.Component;

@Component
public class PaymentMapper {

    public PaymentResponse toResponse(Payment payment) {
        return new PaymentResponse(payment.getId(), payment.getPaymentReference(), payment.getAccount().getId(),
                payment.getAmount(), payment.getCurrency(), payment.getDescription(),
                payment.getStatus(), payment.getCreatedAt());
    }
}
