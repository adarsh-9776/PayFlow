package com.payflow.payment.exception;

public class WalletNotFoundException extends RuntimeException {

    public WalletNotFoundException() {
        this("Wallet not found.");
    }

    public WalletNotFoundException(String message) {
        super(message);
    }
}
