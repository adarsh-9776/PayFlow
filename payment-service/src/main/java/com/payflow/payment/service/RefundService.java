package com.payflow.payment.service;

import com.payflow.payment.dto.RefundDtos.CreateRequest;
import com.payflow.payment.dto.RefundDtos.HistoryResponse;
import com.payflow.payment.dto.RefundDtos.RefundResponse;
import com.payflow.payment.entity.Refund;
import com.payflow.payment.entity.WalletTransaction;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.event.FinancialEvents;
import com.payflow.payment.exception.InvalidPaymentException;
import com.payflow.payment.exception.PaymentNotFoundException;
import com.payflow.payment.exception.RefundConflictException;
import com.payflow.payment.exception.RefundNotFoundException;
import com.payflow.payment.repository.PaymentRepository;
import com.payflow.payment.repository.RefundRepository;
import com.payflow.payment.repository.WalletRepository;
import com.payflow.payment.repository.WalletTransactionRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class RefundService {

    private static final Pattern API_KEY = Pattern.compile("[0-9a-fA-F]{64}");

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final WalletRepository wallets;
    private final WalletTransactionRepository transactions;
    private final FinancialEvents events;

    public RefundService(PaymentRepository payments, RefundRepository refunds, WalletRepository wallets,
                         WalletTransactionRepository transactions, FinancialEvents events) {
        this.payments = payments;
        this.refunds = refunds;
        this.wallets = wallets;
        this.transactions = transactions;
        this.events = events;
    }

    public record CreationResult(RefundResponse refund, boolean created) {
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CreationResult create(UUID merchantId, UUID paymentId, CreateRequest request, String key) {
        validate(request, key);
        // Lock before checking retries or totals so both reflect the previous writer's commit.
        var payment = payments.findForUpdate(merchantId, paymentId).orElseThrow(PaymentNotFoundException::new);
        var previous = refunds.findByPaymentIdAndIdempotencyKey(paymentId, key);
        if (previous.isPresent()) {
            Refund original = previous.get();
            if (original.getAmount().compareTo(request.amount()) != 0
                    || !Objects.equals(original.getReason(), request.reason())) {
                throw new RefundConflictException("This key was used for a different refund.");
            }
            return new CreationResult(RefundResponse.from(original), false);
        }

        if (payment.getStatus() != PaymentStatus.SUCCESS) {
            throw new RefundConflictException("Only successful payments can be refunded.");
        }
        var debit = transactions.findByPaymentId(paymentId)
                .orElseThrow(() -> new RefundConflictException("The payment has no wallet debit."));
        var remaining = payment.getAmount().subtract(refunds.total(paymentId));
        if (request.amount().compareTo(remaining) > 0) {
            throw new RefundConflictException("The refund exceeds the remaining refundable amount.");
        }

        var wallet = wallets.findForUpdate(merchantId, debit.getWalletId())
                .orElseThrow(() -> new RefundConflictException("The original wallet is unavailable."));
        if (!wallet.getCurrency().equals(payment.getCurrency())) {
            throw new RefundConflictException("The original wallet currency does not match the payment.");
        }

        var refund = refunds.saveAndFlush(new Refund(payment, request.amount(), request.reason(), key));
        wallet.credit(refund.getAmount());
        wallets.flush();
        transactions.saveAndFlush(WalletTransaction.refundCredit(wallet, refund));
        events.refundCompleted(merchantId, refund);
        return new CreationResult(RefundResponse.from(refund), true);
    }

    @Transactional(readOnly = true)
    public RefundResponse get(UUID merchantId, UUID paymentId, UUID refundId) {
        payments.findByMerchantIdAndId(merchantId, paymentId).orElseThrow(PaymentNotFoundException::new);
        return refunds.findByPaymentIdAndId(paymentId, refundId).map(RefundResponse::from)
                .orElseThrow(RefundNotFoundException::new);
    }

    @Transactional(readOnly = true)
    public HistoryResponse history(UUID merchantId, UUID paymentId, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new InvalidPaymentException("Use a nonnegative page within range and a size from 1 to 100.");
        }
        payments.findByMerchantIdAndId(merchantId, paymentId).orElseThrow(PaymentNotFoundException::new);
        var history = refunds.findByPaymentIdOrderByCreatedAtDescIdDesc(paymentId, PageRequest.of(page, size));
        return new HistoryResponse(history.map(RefundResponse::from).getContent(), page, size, history.getTotalElements());
    }

    private void validate(CreateRequest request, String key) {
        if (key == null || key.isBlank() || key.length() > 255 || key.contains(",") || API_KEY.matcher(key).find()) {
            throw new InvalidPaymentException("Provide one nonblank refund key of at most 255 characters without commas or credentials.");
        }
        var amount = request.amount();
        if (amount == null || amount.signum() <= 0 || amount.precision() - (long) amount.scale() > 15
                || amount.stripTrailingZeros().scale() > 4) {
            throw new InvalidPaymentException("Enter a positive refund with at most 15 integer and 4 fractional digits.");
        }
        String reason = request.reason();
        if (reason != null && (reason.length() > 255 || reason.indexOf(0) >= 0 || API_KEY.matcher(reason).find())) {
            throw new InvalidPaymentException("Use at most 255 characters without credentials or null characters.");
        }
    }
}
