package com.payflow.payment.processor;

import com.payflow.payment.entity.Payment;

public interface PaymentProcessor {

    boolean process(Payment payment);
}
