package com.payflow.payment;

import com.payflow.payment.entity.Payment;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.exception.InvalidPaymentStateException;
import com.payflow.payment.processor.SimulatedPaymentProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentLifecycleTests {

    private final Payment payment = new Payment(UUID.randomUUID(), BigDecimal.TEN, "INR", "order-1");

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void simulatedOutcomeIsTerminal(boolean approved) {
        var processor = new SimulatedPaymentProcessor(approved);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        payment.startProcessing();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PROCESSING);
        payment.finishProcessing(processor.process(payment));

        PaymentStatus expected = approved ? PaymentStatus.SUCCESS : PaymentStatus.FAILED;
        assertThat(payment.getStatus()).isEqualTo(expected);
        assertThatThrownBy(payment::startProcessing).isInstanceOf(InvalidPaymentStateException.class);
        assertThatThrownBy(() -> payment.finishProcessing(!approved))
                .isInstanceOf(InvalidPaymentStateException.class);
        assertThat(payment.getStatus()).isEqualTo(expected);
    }

    @Test
    void cannotSkipOrRestartProcessing() {
        assertThatThrownBy(() -> payment.finishProcessing(true)).isInstanceOf(InvalidPaymentStateException.class);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        payment.startProcessing();
        assertThatThrownBy(payment::startProcessing).isInstanceOf(InvalidPaymentStateException.class);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PROCESSING);
    }
}
