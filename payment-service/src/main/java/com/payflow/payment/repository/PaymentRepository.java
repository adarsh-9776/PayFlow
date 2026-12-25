package com.payflow.payment.repository;

import com.payflow.payment.entity.Payment;
import com.payflow.payment.enums.PaymentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    interface PaymentSummary {
        Payment getPayment();
        BigDecimal getRefunded();
        boolean getFunded();
    }

    // Both indexed lookups run in the same database snapshot as the payment.
    @Query(value = """
            select p as payment,
                   (select coalesce(sum(r.amount), 0) from Refund r where r.paymentId = p.id) as refunded,
                   exists (select t.id from WalletTransaction t where t.paymentId = p.id) as funded
            from Payment p
            where p.merchantId = :merchantId and (:status is null or p.status = :status)
            order by p.createdAt desc, p.id desc
            """, countQuery = """
            select count(p) from Payment p
            where p.merchantId = :merchantId and (:status is null or p.status = :status)
            """)
    Page<PaymentSummary> listPayments(UUID merchantId, PaymentStatus status, Pageable pageable);

    @Modifying
    @Query(value = """
            INSERT INTO payments (id, merchant_id, amount, currency, status, idempotency_key, created_at, updated_at)
            VALUES (gen_random_uuid(), :merchantId, :amount, :currency, 'PENDING', :key, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON CONFLICT (merchant_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(UUID merchantId, BigDecimal amount, String currency, String key);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.merchantId = :merchantId and p.id = :id")
    Optional<Payment> findForUpdate(UUID merchantId, UUID id);

    Optional<Payment> findByMerchantIdAndId(UUID merchantId, UUID id);

    List<Payment> findByMerchantId(UUID merchantId);

    Optional<Payment> findByMerchantIdAndIdempotencyKey(UUID merchantId, String idempotencyKey);
}
