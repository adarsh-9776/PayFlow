package com.payflow.payment.exception;

public class InvalidPaymentStateException extends RuntimeException {

    public InvalidPaymentStateException() {
        super("The payment cannot be processed in its current state.");
    }
}
