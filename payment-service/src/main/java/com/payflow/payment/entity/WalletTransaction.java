package com.payflow.payment.entity;

import com.payflow.payment.enums.WalletTransactionType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "wallet_transactions")
public class WalletTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "wallet_id", nullable = false)
    private UUID walletId;

    @Enumerated(EnumType.STRING)
    @Column(name = "transaction_type", nullable = false, length = 6)
    private WalletTransactionType type;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "resulting_balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal resultingBalance;

    @Column(name = "idempotency_key")
    private String idempotencyKey;

    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(name = "refund_id")
    private UUID refundId;

    @Column(name = "transfer_id")
    private UUID transferId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "sequence_number", insertable = false, updatable = false)
    private Long sequenceNumber;

    protected WalletTransaction() {
    }

    public WalletTransaction(Wallet wallet, WalletTransactionType type, BigDecimal amount, String key) {
        this.walletId = wallet.getId();
        this.type = type;
        this.amount = amount.setScale(4);
        this.resultingBalance = wallet.getBalance();
        this.idempotencyKey = key;
        this.createdAt = wallet.getUpdatedAt();
    }

    public UUID getId() {
        return id;
    }

    public UUID getWalletId() {
        return walletId;
    }

    public static WalletTransaction paymentDebit(Wallet wallet, Payment payment) {
        var debit = new WalletTransaction(wallet, WalletTransactionType.DEBIT, payment.getAmount(), null);
        debit.paymentId = payment.getId();
        return debit;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public static WalletTransaction refundCredit(Wallet wallet, Refund refund) {
        var credit = new WalletTransaction(wallet, WalletTransactionType.CREDIT, refund.getAmount(), null);
        credit.refundId = refund.getId();
        return credit;
    }

    public UUID getRefundId() {
        return refundId;
    }

    public static WalletTransaction transferEntry(Wallet wallet, WalletTransfer transfer) {
        WalletTransactionType type = wallet.getId().equals(transfer.getSenderWalletId())
                ? WalletTransactionType.DEBIT : WalletTransactionType.CREDIT;
        var entry = new WalletTransaction(wallet, type, transfer.getAmount(), null);
        entry.transferId = transfer.getId();
        return entry;
    }

    public UUID getTransferId() {
        return transferId;
    }

    public WalletTransactionType getType() {
        return type;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BigDecimal getResultingBalance() {
        return resultingBalance;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
