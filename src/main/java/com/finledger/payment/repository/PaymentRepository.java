package com.finledger.payment.repository;

import com.finledger.payment.domain.Payment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Page<Payment> findByAccount_Id(UUID accountId, Pageable pageable);

    Optional<Payment> findByAccount_IdAndIdempotencyKey(UUID accountId, String idempotencyKey);
}
