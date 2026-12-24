package com.payflow.payment.repository;

import com.payflow.payment.entity.Wallet;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface WalletRepository extends Repository<Wallet, UUID> {

    @Modifying
    @Query(value = """
            INSERT INTO wallets (merchant_id, currency) VALUES (:merchantId, :currency)
            ON CONFLICT (merchant_id, currency) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(UUID merchantId, String currency);

    Optional<Wallet> findByMerchantIdAndCurrency(UUID merchantId, String currency);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.merchantId = :merchantId and w.currency = :currency")
    Optional<Wallet> findByCurrencyForUpdate(UUID merchantId, String currency);

    Optional<Wallet> findByMerchantIdAndId(UUID merchantId, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.merchantId = :merchantId and w.id = :id")
    Optional<Wallet> findForUpdate(UUID merchantId, UUID id);

    void flush();
}
