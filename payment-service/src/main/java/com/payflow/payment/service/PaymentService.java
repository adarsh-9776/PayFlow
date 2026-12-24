package com.payflow.payment.service;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.PaymentResponse;
import com.payflow.payment.entity.Payment;
import com.payflow.payment.exception.IdempotencyConflictException;
import com.payflow.payment.exception.InvalidPaymentException;
import com.payflow.payment.exception.PaymentNotFoundException;
import com.payflow.payment.processor.PaymentProcessor;
import com.payflow.payment.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

@Service
public class PaymentService {

    private final PaymentRepository payments;
    private final PaymentProcessor processor;

    public PaymentService(PaymentRepository payments, PaymentProcessor processor) {
        this.payments = payments;
        this.processor = processor;
    }

    public record CreationResult(PaymentResponse payment, boolean created) {
    }

    @Transactional
    public CreationResult create(UUID merchantId, CreatePaymentRequest request, String key) {
        validate(request, key);
        int inserted = payments.insertIfAbsent(merchantId, request.amount(), request.currency(), key);

        // A separate read sees the winning transaction after a concurrent insert commits.
        Payment payment = payments.findByMerchantIdAndIdempotencyKey(merchantId, key)
                .orElseThrow();
        if (payment.getAmount().compareTo(request.amount()) != 0
                || !payment.getCurrency().equals(request.currency())) {
            throw new IdempotencyConflictException();
        }
        return new CreationResult(PaymentResponse.from(payment), inserted == 1);
    }

    @Transactional
    public PaymentResponse process(UUID merchantId, UUID id) {
        Payment payment = payments.findForUpdate(merchantId, id).orElseThrow(PaymentNotFoundException::new);
        payment.startProcessing();
        boolean approved = processor.process(payment);
        payment.finishProcessing(approved);
        // Run the entity's timestamp callback before building the response.
        payments.flush();
        return PaymentResponse.from(payment);
    }

    @Transactional(readOnly = true)
    public PaymentResponse findById(UUID merchantId, UUID id) {
        return payments.findByMerchantIdAndId(merchantId, id)
                .map(PaymentResponse::from)
                .orElseThrow(PaymentNotFoundException::new);
    }

    private void validate(CreatePaymentRequest request, String key) {
        if (key == null || key.isBlank() || key.length() > 255) {
            throw new InvalidPaymentException("Idempotency-Key must contain 1 to 255 nonblank characters.");
        }
        BigDecimal amount = request.amount();
        if (amount == null || amount.signum() <= 0 || amount.precision() - (long) amount.scale() > 15
                || amount.stripTrailingZeros().scale() > 4) {
            throw new InvalidPaymentException(
                    "Amount must be positive with at most 15 integer digits and 4 fractional digits.");
        }
        if (request.currency() == null || !request.currency().matches("[A-Z]{3}")) {
            throw new InvalidPaymentException("Currency must contain three uppercase letters.");
        }
    }
}
