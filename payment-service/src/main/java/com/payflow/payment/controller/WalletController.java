package com.payflow.payment.controller;

import com.payflow.payment.dto.TransferDtos;
import com.payflow.payment.dto.PageResponse;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.dto.WalletDtos.CreateRequest;
import com.payflow.payment.dto.WalletDtos.HistoryResponse;
import com.payflow.payment.dto.WalletDtos.TransactionResponse;
import com.payflow.payment.dto.WalletDtos.WalletResponse;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.exception.InvalidWalletException;
import com.payflow.payment.service.WalletService;
import com.payflow.payment.service.WalletTransferService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private final WalletService wallets;
    private final WalletTransferService transfers;

    public WalletController(WalletService wallets, WalletTransferService transfers) {
        this.wallets = wallets;
        this.transfers = transfers;
    }

    @GetMapping
    public PageResponse<WalletResponse> list(@AuthenticationPrincipal UUID merchantId,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        return wallets.list(merchantId, page, size);
    }

    @PostMapping
    public ResponseEntity<WalletResponse> create(@AuthenticationPrincipal UUID merchantId,
                                                 @Valid @RequestBody CreateRequest request) {
        WalletResponse wallet = wallets.create(merchantId, request.currency());
        return ResponseEntity.created(URI.create("/api/v1/wallets/" + wallet.id())).body(wallet);
    }

    @GetMapping("/{id}")
    public WalletResponse get(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID id) {
        return wallets.get(merchantId, id);
    }

    @PostMapping("/{id}/credit")
    public TransactionResponse credit(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID id,
                                      @Valid @RequestBody BalanceRequest request,
                                      @RequestHeader HttpHeaders headers) {
        return wallets.changeBalance(merchantId, id, WalletTransactionType.CREDIT, request, idempotencyKey(headers));
    }

    @PostMapping("/{id}/debit")
    public TransactionResponse debit(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID id,
                                     @Valid @RequestBody BalanceRequest request,
                                     @RequestHeader HttpHeaders headers) {
        return wallets.changeBalance(merchantId, id, WalletTransactionType.DEBIT, request, idempotencyKey(headers));
    }

    @PostMapping("/{walletId}/transfers")
    public ResponseEntity<TransferDtos.TransferResponse> transfer(@AuthenticationPrincipal UUID merchantId,
                                                                 @PathVariable UUID walletId,
                                                                 @RequestBody TransferDtos.CreateRequest request,
                                                                 @RequestHeader HttpHeaders headers) {
        var result = transfers.create(merchantId, walletId, request, idempotencyKey(headers));
        if (result.created()) {
            URI location = URI.create("/api/v1/wallets/" + walletId + "/transfers/" + result.transfer().id());
            return ResponseEntity.created(location).body(result.transfer());
        }
        return ResponseEntity.ok(result.transfer());
    }

    @GetMapping("/{walletId}/transfers")
    public TransferDtos.HistoryResponse transfers(@AuthenticationPrincipal UUID merchantId,
                                                   @PathVariable UUID walletId,
                                                   @RequestParam(defaultValue = "0") int page,
                                                   @RequestParam(defaultValue = "20") int size) {
        return transfers.history(merchantId, walletId, page, size);
    }

    @GetMapping("/{walletId}/transfers/{transferId}")
    public TransferDtos.TransferResponse getTransfer(@AuthenticationPrincipal UUID merchantId,
                                                     @PathVariable UUID walletId, @PathVariable UUID transferId) {
        return transfers.get(merchantId, walletId, transferId);
    }

    private String idempotencyKey(HttpHeaders headers) {
        var keys = headers.get("Idempotency-Key");
        if (keys == null || keys.size() != 1) {
            throw new InvalidWalletException("Provide exactly one Idempotency-Key header.");
        }
        return keys.getFirst();
    }

    @GetMapping("/{id}/transactions")
    public HistoryResponse history(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID id,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size) {
        return wallets.history(merchantId, id, page, size);
    }
}
