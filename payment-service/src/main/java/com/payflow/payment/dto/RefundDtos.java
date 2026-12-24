package com.payflow.payment.dto;

import com.payflow.payment.entity.Refund;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class RefundDtos {

    private RefundDtos() {
    }

    public record CreateRequest(BigDecimal amount, String reason) {
        public CreateRequest {
            if (reason != null) {
                reason = reason.isBlank() ? null : reason.strip();
            }
        }
    }

    public record RefundResponse(UUID id, UUID paymentId, BigDecimal amount, String currency,
                                 String reason, Instant createdAt) {
        public static RefundResponse from(Refund refund) {
            return new RefundResponse(refund.getId(), refund.getPaymentId(), refund.getAmount(),
                    refund.getCurrency(), refund.getReason(), refund.getCreatedAt());
        }
    }

    public record HistoryResponse(List<RefundResponse> items, int page, int size, long totalElements) {
    }
}
