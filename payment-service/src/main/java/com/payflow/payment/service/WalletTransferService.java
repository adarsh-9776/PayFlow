package com.payflow.payment.service;

import com.payflow.payment.dto.TransferDtos.CreateRequest;
import com.payflow.payment.dto.TransferDtos.HistoryResponse;
import com.payflow.payment.dto.TransferDtos.TransferResponse;
import com.payflow.payment.entity.Wallet;
import com.payflow.payment.entity.WalletTransaction;
import com.payflow.payment.entity.WalletTransfer;
import com.payflow.payment.event.FinancialEvents;
import com.payflow.payment.exception.InvalidWalletException;
import com.payflow.payment.exception.WalletConflictException;
import com.payflow.payment.exception.WalletNotFoundException;
import com.payflow.payment.repository.WalletRepository;
import com.payflow.payment.repository.WalletTransactionRepository;
import com.payflow.payment.repository.WalletTransferRepository;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class WalletTransferService {

    private static final Pattern API_KEY = Pattern.compile("[0-9a-fA-F]{64}");

    private final WalletRepository wallets;
    private final WalletTransferRepository transfers;
    private final WalletTransactionRepository transactions;
    private final EntityManager entityManager;
    private final FinancialEvents events;

    public WalletTransferService(WalletRepository wallets, WalletTransferRepository transfers,
                                 WalletTransactionRepository transactions, EntityManager entityManager,
                                 FinancialEvents events) {
        this.wallets = wallets;
        this.transfers = transfers;
        this.transactions = transactions;
        this.entityManager = entityManager;
        this.events = events;
    }

    public record CreationResult(TransferResponse transfer, boolean created) {
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CreationResult create(UUID merchantId, UUID senderId, CreateRequest request, String key) {
        validate(request, key);
        // Check ownership without loading a potentially stale balance before the lock.
        requireOwner(merchantId, senderId);
        UUID receiverId = request.receiverWalletId();
        if (senderId.equals(receiverId)) {
            throw new WalletConflictException("Choose a different receiver wallet.");
        }

        var locked = wallets.lockForTransfer(senderId, receiverId);
        // A joining transaction may already have loaded these wallets before another writer committed.
        locked.forEach(entityManager::refresh);
        Wallet sender = locked.stream().filter(wallet -> wallet.getId().equals(senderId)
                && wallet.getMerchantId().equals(merchantId)).findFirst().orElseThrow(WalletNotFoundException::new);

        var previous = transfers.findBySenderWalletIdAndIdempotencyKey(senderId, key);
        if (previous.isPresent()) {
            var original = previous.get();
            if (!original.getReceiverWalletId().equals(receiverId) || original.getAmount().compareTo(request.amount()) != 0) {
                throw new WalletConflictException("This key was used for a different transfer.");
            }
            return new CreationResult(TransferResponse.from(original), false);
        }

        Wallet receiver = locked.stream().filter(wallet -> wallet.getId().equals(receiverId))
                .findFirst().orElseThrow(WalletNotFoundException::new);
        if (receiver.getMerchantId().equals(merchantId)) {
            throw new WalletConflictException("Choose a wallet owned by another merchant.");
        }
        if (!sender.getCurrency().equals(receiver.getCurrency())) {
            throw new WalletConflictException("Transfer wallets must use the same currency.");
        }

        var transfer = new WalletTransfer(sender, receiver, request.amount(), key);
        sender.debit(transfer.getAmount());
        receiver.credit(transfer.getAmount());
        wallets.flush();
        transfers.saveAndFlush(transfer);
        transactions.saveAndFlush(WalletTransaction.transferEntry(sender, transfer));
        transactions.saveAndFlush(WalletTransaction.transferEntry(receiver, transfer));
        events.transferCompleted(transfer);
        return new CreationResult(TransferResponse.from(transfer), true);
    }

    @Transactional(readOnly = true)
    public TransferResponse get(UUID merchantId, UUID walletId, UUID transferId) {
        requireOwner(merchantId, walletId);
        return transfers.findForWallet(walletId, transferId).map(TransferResponse::from)
                .orElseThrow(() -> new WalletNotFoundException("Transfer not found."));
    }

    @Transactional(readOnly = true)
    public HistoryResponse history(UUID merchantId, UUID walletId, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new InvalidWalletException("Use a nonnegative page within range and a size from 1 to 100.");
        }
        requireOwner(merchantId, walletId);
        var history = transfers.history(walletId, PageRequest.of(page, size));
        return new HistoryResponse(history.map(TransferResponse::from).getContent(), page, size, history.getTotalElements());
    }

    private void requireOwner(UUID merchantId, UUID walletId) {
        if (!wallets.existsByMerchantIdAndId(merchantId, walletId)) {
            throw new WalletNotFoundException();
        }
    }

    private void validate(CreateRequest request, String key) {
        if (key == null || key.isBlank() || key.length() > 255 || key.contains(",") || API_KEY.matcher(key).find()) {
            throw new InvalidWalletException("Provide a nonblank transfer key of up to 255 characters without commas or credentials.");
        }
        if (request.receiverWalletId() == null) {
            throw new InvalidWalletException("Provide a receiver wallet ID.");
        }
        var amount = request.amount();
        if (amount == null || amount.signum() <= 0 || amount.precision() - (long) amount.scale() > 15
                || amount.stripTrailingZeros().scale() > 4) {
            throw new InvalidWalletException("Enter a positive amount with at most 15 integer and 4 fractional digits.");
        }
    }
}
