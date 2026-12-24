package com.payflow.payment.exception;

public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException() {
        super("This idempotency key was already used with different payment details.");
    }
}
