package com.payflow.payment.service;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.PageResponse;
import com.payflow.payment.dto.PaymentResponse;
import com.payflow.payment.entity.Payment;
import com.payflow.payment.entity.Wallet;
import com.payflow.payment.entity.WalletTransaction;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.event.FinancialEvents;
import com.payflow.payment.exception.IdempotencyConflictException;
import com.payflow.payment.exception.InvalidPaymentException;
import com.payflow.payment.exception.PaymentNotFoundException;
import com.payflow.payment.exception.WalletConflictException;
import com.payflow.payment.processor.PaymentProcessor;
import com.payflow.payment.repository.PaymentRepository;
import com.payflow.payment.repository.RefundRepository;
import com.payflow.payment.repository.WalletRepository;
import com.payflow.payment.repository.WalletTransactionRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

@Service
public class PaymentService {

    private final PaymentRepository payments;
    private final PaymentProcessor processor;
    private final WalletRepository wallets;
    private final WalletTransactionRepository transactions;
    private final RefundRepository refunds;
    private final FinancialEvents events;

    public PaymentService(PaymentRepository payments, PaymentProcessor processor,
                          WalletRepository wallets, WalletTransactionRepository transactions,
                          RefundRepository refunds, FinancialEvents events) {
        this.payments = payments;
        this.processor = processor;
        this.wallets = wallets;
        this.transactions = transactions;
        this.refunds = refunds;
        this.events = events;
    }

    public record CreationResult(PaymentResponse payment, boolean created) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<PaymentResponse> list(UUID merchantId, int page, int size, String status) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new InvalidPaymentException("Use a nonnegative page within range and a size from 1 to 100.");
        }
        PaymentStatus filter;
        try {
            filter = status == null ? null : PaymentStatus.valueOf(status);
        } catch (IllegalArgumentException invalid) {
            throw new InvalidPaymentException("Use PENDING, PROCESSING, SUCCESS or FAILED for status.");
        }
        var results = payments.listPayments(merchantId, filter, PageRequest.of(page, size));
        return PageResponse.from(results.map(row -> PaymentResponse.from(
                row.getPayment(), row.getRefunded(), row.getFunded())));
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
        return new CreationResult(response(payment), inserted == 1);
    }

    @Transactional
    public PaymentResponse process(UUID merchantId, UUID id) {
        // Always lock the payment before its wallet. Manual operations lock only the wallet.
        Payment payment = payments.findForUpdate(merchantId, id).orElseThrow(PaymentNotFoundException::new);
        payment.startProcessing();
        Wallet wallet = wallets.findByCurrencyForUpdate(merchantId, payment.getCurrency())
                .orElseThrow(() -> new WalletConflictException("No wallet exists for the payment currency."));
        wallet.requireSufficientFunds(payment.getAmount());

        boolean approved = processor.process(payment);
        payment.finishProcessing(approved);
        if (approved) {
            wallet.debit(payment.getAmount());
            wallets.flush();
            transactions.save(WalletTransaction.paymentDebit(wallet, payment));
        }
        // Run the entity's timestamp callback before building the response.
        payments.flush();
        events.paymentProcessed(payment);
        return PaymentResponse.from(payment, BigDecimal.ZERO, approved);
    }

    @Transactional(readOnly = true)
    public PaymentResponse findById(UUID merchantId, UUID id) {
        return payments.findByMerchantIdAndId(merchantId, id)
                .map(this::response)
                .orElseThrow(PaymentNotFoundException::new);
    }

    private PaymentResponse response(Payment payment) {
        boolean funded = payment.getStatus() == PaymentStatus.SUCCESS
                && transactions.findByPaymentId(payment.getId()).isPresent();
        BigDecimal refunded = funded ? refunds.total(payment.getId()) : BigDecimal.ZERO;
        return PaymentResponse.from(payment, refunded, funded);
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
