package com.payflow.payment.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.payflow.payment.entity.Wallet;
import com.payflow.payment.entity.WalletTransaction;
import com.payflow.payment.enums.WalletTransactionType;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class WalletDtos {

    private WalletDtos() {
    }

    public record CreateRequest(
            @NotNull @Pattern(regexp = "[A-Z]{3}", message = "must contain three uppercase letters") String currency) {
    }

    public record BalanceRequest(
            @NotNull @Positive @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}", message = "must contain three uppercase letters") String currency) {

        public BalanceRequest {
            // Remove only insignificant zeros before validation. Never round a request.
            if (amount != null && amount.scale() > 4) {
                amount = amount.stripTrailingZeros();
            }
        }
    }

    public record WalletResponse(UUID id, UUID merchantId, String currency, BigDecimal balance,
                                 Instant createdAt, Instant updatedAt) {
        public static WalletResponse from(Wallet wallet) {
            return new WalletResponse(wallet.getId(), wallet.getMerchantId(), wallet.getCurrency(),
                    wallet.getBalance(), wallet.getCreatedAt(), wallet.getUpdatedAt());
        }
    }

    public record TransactionResponse(UUID id, UUID walletId, WalletTransactionType type, BigDecimal amount,
                                      BigDecimal resultingBalance, Instant createdAt,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) UUID paymentId,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) UUID refundId,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) UUID transferId) {
        public static TransactionResponse from(WalletTransaction transaction) {
            return new TransactionResponse(transaction.getId(), transaction.getWalletId(), transaction.getType(),
                    transaction.getAmount(), transaction.getResultingBalance(), transaction.getCreatedAt(),
                    transaction.getPaymentId(), transaction.getRefundId(), transaction.getTransferId());
        }
    }

    public record HistoryResponse(List<TransactionResponse> items, int page, int size, long totalElements) {
    }
}
