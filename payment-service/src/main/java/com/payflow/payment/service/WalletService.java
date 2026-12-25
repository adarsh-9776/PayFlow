package com.payflow.payment.service;

import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.dto.PageResponse;
import com.payflow.payment.dto.WalletDtos.HistoryResponse;
import com.payflow.payment.dto.WalletDtos.TransactionResponse;
import com.payflow.payment.dto.WalletDtos.WalletResponse;
import com.payflow.payment.entity.Wallet;
import com.payflow.payment.entity.WalletTransaction;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.exception.InvalidWalletException;
import com.payflow.payment.exception.WalletConflictException;
import com.payflow.payment.exception.WalletNotFoundException;
import com.payflow.payment.repository.WalletRepository;
import com.payflow.payment.repository.WalletTransactionRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class WalletService {

    private final WalletRepository wallets;
    private final WalletTransactionRepository transactions;

    public WalletService(WalletRepository wallets, WalletTransactionRepository transactions) {
        this.wallets = wallets;
        this.transactions = transactions;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResponse<WalletResponse> list(UUID merchantId, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new InvalidWalletException("Use a nonnegative page within range and a size from 1 to 100.");
        }
        var results = wallets.findByMerchantIdOrderByCurrencyAsc(merchantId, PageRequest.of(page, size));
        return PageResponse.from(results.map(WalletResponse::from));
    }

    @Transactional
    public WalletResponse create(UUID merchantId, String currency) {
        if (wallets.insertIfAbsent(merchantId, currency) == 0) {
            throw new WalletConflictException("A wallet already exists for this currency.");
        }
        return WalletResponse.from(wallets.findByMerchantIdAndCurrency(merchantId, currency).orElseThrow());
    }

    @Transactional(readOnly = true)
    public WalletResponse get(UUID merchantId, UUID id) {
        return WalletResponse.from(findWallet(merchantId, id));
    }

    @Transactional
    public TransactionResponse changeBalance(UUID merchantId, UUID id, WalletTransactionType type,
                                             BalanceRequest request, String key) {
        if (key == null || key.isBlank() || key.length() > 255) {
            throw new InvalidWalletException("Provide a nonblank Idempotency-Key of at most 255 characters.");
        }

        // Lock before the retry lookup so a waiting request sees the committed transaction.
        Wallet wallet = wallets.findForUpdate(merchantId, id).orElseThrow(WalletNotFoundException::new);
        var existing = transactions.findByWalletIdAndIdempotencyKey(id, key);
        boolean sameCurrency = wallet.getCurrency().equals(request.currency());
        if (existing.isPresent()) {
            WalletTransaction previous = existing.get();
            if (previous.getType() != type || !sameCurrency || previous.getAmount().compareTo(request.amount()) != 0) {
                throw new WalletConflictException("This key was used for a different wallet operation.");
            }
            return TransactionResponse.from(previous);
        }

        if (!sameCurrency) {
            throw new InvalidWalletException("Currency must match the wallet currency.");
        }
        switch (type) {
            case CREDIT -> wallet.credit(request.amount());
            case DEBIT -> wallet.debit(request.amount());
        }
        wallets.flush();
        var transaction = new WalletTransaction(wallet, type, request.amount(), key);
        return TransactionResponse.from(transactions.save(transaction));
    }

    @Transactional(readOnly = true)
    public HistoryResponse history(UUID merchantId, UUID id, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new InvalidWalletException("Use a nonnegative page within range and a size from 1 to 100.");
        }
        findWallet(merchantId, id);
        var history = transactions.findByWalletIdOrderBySequenceNumberDesc(id, PageRequest.of(page, size));
        return new HistoryResponse(history.map(TransactionResponse::from).getContent(),
                page, size, history.getTotalElements());
    }

    private Wallet findWallet(UUID merchantId, UUID id) {
        return wallets.findByMerchantIdAndId(merchantId, id).orElseThrow(WalletNotFoundException::new);
    }
}
