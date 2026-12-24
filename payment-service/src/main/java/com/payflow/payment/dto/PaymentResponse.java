package com.payflow.payment.dto;

import com.payflow.payment.entity.Payment;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.enums.RefundStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentResponse(UUID id, UUID merchantId, BigDecimal amount, String currency,
                              PaymentStatus status, Instant createdAt, Instant updatedAt,
                              BigDecimal refundedAmount, BigDecimal remainingRefundableAmount,
                              RefundStatus refundStatus) {

    public static PaymentResponse from(Payment payment, BigDecimal refunded, boolean funded) {
        BigDecimal remaining = funded ? payment.getAmount().subtract(refunded) : BigDecimal.ZERO;
        RefundStatus status = RefundStatus.NOT_REFUNDED;
        if (refunded.signum() > 0) {
            status = remaining.signum() == 0 ? RefundStatus.FULLY_REFUNDED : RefundStatus.PARTIALLY_REFUNDED;
        }
        return new PaymentResponse(payment.getId(), payment.getMerchantId(), payment.getAmount(),
                payment.getCurrency(), payment.getStatus(), payment.getCreatedAt(), payment.getUpdatedAt(),
                refunded, remaining, status);
    }
}
