package com.payflow.payment.exception;

public class RefundNotFoundException extends RuntimeException {

    public RefundNotFoundException() {
        super("Refund not found.");
    }
}
