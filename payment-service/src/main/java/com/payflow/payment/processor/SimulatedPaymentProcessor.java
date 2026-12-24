package com.payflow.payment.processor;

import com.payflow.payment.entity.Payment;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SimulatedPaymentProcessor implements PaymentProcessor {

    private final boolean approved;

    public SimulatedPaymentProcessor(@Value("${payflow.simulation.approved:true}") boolean approved) {
        this.approved = approved;
    }

    @Override
    public boolean process(Payment payment) {
        return approved;
    }
}
