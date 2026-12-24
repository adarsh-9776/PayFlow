package com.payflow.payment.dto;

import com.payflow.payment.entity.WalletTransfer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TransferDtos {

    private TransferDtos() {
    }

    public record CreateRequest(UUID receiverWalletId, BigDecimal amount) {
    }

    public record TransferResponse(UUID id, UUID senderWalletId, UUID receiverWalletId,
                                   BigDecimal amount, String currency, Instant createdAt) {
        public static TransferResponse from(WalletTransfer transfer) {
            return new TransferResponse(transfer.getId(), transfer.getSenderWalletId(), transfer.getReceiverWalletId(),
                    transfer.getAmount(), transfer.getCurrency(), transfer.getCreatedAt());
        }
    }

    public record HistoryResponse(List<TransferResponse> items, int page, int size, long totalElements) {
    }
}
