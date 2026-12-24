package com.payflow.payment.repository;

import com.payflow.payment.entity.WalletTransfer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface WalletTransferRepository extends Repository<WalletTransfer, UUID> {

    WalletTransfer saveAndFlush(WalletTransfer transfer);

    Optional<WalletTransfer> findBySenderWalletIdAndIdempotencyKey(UUID senderWalletId, String key);

    @Query("""
            select t from WalletTransfer t where t.id = :transferId
            and (t.senderWalletId = :walletId or t.receiverWalletId = :walletId)
            """)
    Optional<WalletTransfer> findForWallet(UUID walletId, UUID transferId);

    @Query("""
            select t from WalletTransfer t where t.senderWalletId = :walletId or t.receiverWalletId = :walletId
            order by t.createdAt desc, t.id desc
            """)
    Page<WalletTransfer> history(UUID walletId, Pageable pageable);
}
