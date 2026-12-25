package com.payflow.payment.controller;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.PageResponse;
import com.payflow.payment.dto.PaymentResponse;
import com.payflow.payment.exception.InvalidPaymentException;
import com.payflow.payment.service.PaymentService;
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

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @GetMapping
    public PageResponse<PaymentResponse> list(@AuthenticationPrincipal UUID merchantId,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "20") int size,
                                              @RequestParam(required = false) String status) {
        return payments.list(merchantId, page, size, status);
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> create(
            @AuthenticationPrincipal UUID merchantId,
            @RequestBody CreatePaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var result = payments.create(merchantId, request, key);
        if (result.created()) {
            URI location = URI.create("/api/v1/payments/" + result.payment().id());
            return ResponseEntity.created(location).body(result.payment());
        }
        return ResponseEntity.ok(result.payment());
    }

    @PostMapping("/{id}/process")
    public PaymentResponse process(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID id,
                                   InputStream body) throws IOException {
        if (body.read() != -1) {
            throw new InvalidPaymentException("Payment processing does not accept a request body.");
        }
        return payments.process(merchantId, id);
    }

    @GetMapping("/{id}")
    public PaymentResponse findById(@AuthenticationPrincipal UUID merchantId, @PathVariable UUID id) {
        return payments.findById(merchantId, id);
    }
}
