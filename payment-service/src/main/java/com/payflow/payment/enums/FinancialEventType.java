package com.payflow.payment.enums;

public enum FinancialEventType {
    PAYMENT_SUCCEEDED("PAYMENT"),
    PAYMENT_FAILED("PAYMENT"),
    REFUND_COMPLETED("REFUND"),
    WALLET_TRANSFER_COMPLETED("WALLET_TRANSFER");

    private final String aggregateType;

    FinancialEventType(String aggregateType) {
        this.aggregateType = aggregateType;
    }

    public String aggregateType() {
        return aggregateType;
    }
}
