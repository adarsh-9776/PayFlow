package com.payflow.payment.entity;

import com.payflow.payment.exception.InvalidWalletException;
import com.payflow.payment.exception.WalletConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Entity
@Table(name = "wallets")
public class Wallet {

    @Id
    private UUID id;

    @Column(name = "merchant_id", nullable = false, updatable = false)
    private UUID merchantId;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal balance;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Wallet() {
    }

    public void credit(BigDecimal amount) {
        validateAmount(amount);
        BigDecimal next = balance.add(amount);
        if (next.precision() > 19) {
            throw new WalletConflictException("The credit would exceed the wallet balance limit.");
        }
        balance = next;
        updatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public void requireSufficientFunds(BigDecimal amount) {
        validateAmount(amount);
        if (balance.compareTo(amount) < 0) {
            throw new WalletConflictException("Insufficient wallet balance.");
        }
    }

    public void debit(BigDecimal amount) {
        requireSufficientFunds(amount);
        balance = balance.subtract(amount);
        updatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private void validateAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.scale() > 4
                || amount.precision() - (long) amount.scale() > 15) {
            throw new InvalidWalletException("Enter a positive amount within the wallet precision limits.");
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getMerchantId() {
        return merchantId;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getBalance() {
        return balance;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
