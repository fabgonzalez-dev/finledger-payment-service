package com.finledger.payment.repository;

import com.finledger.payment.domain.Account;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    List<Account> findAllByOrderByAccountNumberAsc();

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE accounts SET balance = balance - :amount, updated_at = :updatedAt
            WHERE id = :accountId AND status = 'ACTIVE' AND currency = :currency AND balance >= :amount
            """, nativeQuery = true)
    int debitIfEligible(@Param("accountId") UUID accountId, @Param("amount") BigDecimal amount,
                        @Param("currency") String currency, @Param("updatedAt") Instant updatedAt);
}
