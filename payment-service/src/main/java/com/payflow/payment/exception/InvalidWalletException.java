package com.payflow.payment.exception;

public class InvalidWalletException extends RuntimeException {

    public InvalidWalletException(String message) {
        super(message);
    }
}
