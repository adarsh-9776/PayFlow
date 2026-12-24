package com.payflow.payment.repository;

import com.payflow.payment.entity.Refund;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

public interface RefundRepository extends Repository<Refund, UUID> {

    Refund saveAndFlush(Refund refund);

    Optional<Refund> findByPaymentIdAndIdempotencyKey(UUID paymentId, String key);

    Optional<Refund> findByPaymentIdAndId(UUID paymentId, UUID id);

    Page<Refund> findByPaymentIdOrderByCreatedAtDescIdDesc(UUID paymentId, Pageable pageable);

    @Query("select coalesce(sum(r.amount), 0) from Refund r where r.paymentId = :paymentId")
    BigDecimal total(UUID paymentId);
}
