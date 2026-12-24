package com.payflow.payment.dto;

import java.math.BigDecimal;

public record CreatePaymentRequest(BigDecimal amount, String currency) {
}
