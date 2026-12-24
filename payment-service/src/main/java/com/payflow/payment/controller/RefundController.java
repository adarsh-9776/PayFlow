package com.payflow.payment.controller;

import com.payflow.payment.dto.RefundDtos.CreateRequest;
import com.payflow.payment.dto.RefundDtos.HistoryResponse;
import com.payflow.payment.dto.RefundDtos.RefundResponse;
import com.payflow.payment.exception.InvalidPaymentException;
import com.payflow.payment.service.RefundService;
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
@RequestMapping("/api/v1/payments/{paymentId}/refunds")
public class RefundController {

    private final RefundService refunds;

    public RefundController(RefundService refunds) {
        this.refunds = refunds;
    }

    @PostMapping
    public ResponseEntity<RefundResponse> create(@AuthenticationPrincipal UUID merchantId,
                                                  @PathVariable UUID paymentId,
                                                  @RequestBody CreateRequest request,
                                                  @RequestHeader HttpHeaders headers) {
        var keys = headers.get("Idempotency-Key");
        if (keys == null || keys.size() != 1) {
            throw new InvalidPaymentException("Provide exactly one Idempotency-Key header.");
        }
        var result = refunds.create(merchantId, paymentId, request, keys.getFirst());
        if (result.created()) {
            URI location = URI.create("/api/v1/payments/" + paymentId + "/refunds/" + result.refund().id());
            return ResponseEntity.created(location).body(result.refund());
        }
        return ResponseEntity.ok(result.refund());
    }

    @GetMapping
    public HistoryResponse history(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID paymentId,
                                   @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "20") int size) {
        return refunds.history(merchantId, paymentId, page, size);
    }

    @GetMapping("/{refundId}")
    public RefundResponse get(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID paymentId,
                              @PathVariable UUID refundId) {
        return refunds.get(merchantId, paymentId, refundId);
    }
}
