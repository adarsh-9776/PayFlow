package com.payflow.payment.dto;

import com.payflow.payment.entity.Payment;
import com.payflow.payment.enums.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentResponse(UUID id, UUID merchantId, BigDecimal amount, String currency,
                              PaymentStatus status, Instant createdAt, Instant updatedAt) {

    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(payment.getId(), payment.getMerchantId(), payment.getAmount(),
                payment.getCurrency(), payment.getStatus(), payment.getCreatedAt(), payment.getUpdatedAt());
    }
}
