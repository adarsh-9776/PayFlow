package com.payflow.payment.repository;

import com.payflow.payment.entity.WalletTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface WalletTransactionRepository extends Repository<WalletTransaction, UUID> {

    WalletTransaction save(WalletTransaction transaction);

    WalletTransaction saveAndFlush(WalletTransaction transaction);

    Optional<WalletTransaction> findByPaymentId(UUID paymentId);

    Optional<WalletTransaction> findByWalletIdAndIdempotencyKey(UUID walletId, String key);

    Page<WalletTransaction> findByWalletIdOrderBySequenceNumberDesc(UUID walletId, Pageable pageable);
}
