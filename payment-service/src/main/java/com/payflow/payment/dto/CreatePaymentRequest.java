package com.payflow.payment.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record CreatePaymentRequest(UUID merchantId, BigDecimal amount, String currency) {
}
