package com.tomato.tomato_backend.controller;

import com.tomato.tomato_backend.service.PaymentService;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
public class PaymentController {
    private final PaymentService payments;

    public PaymentController(PaymentService payments) { this.payments = payments; }

    @PostMapping("/api/payments/webhook")
    public Map<String, String> webhook(@RequestHeader(value = "X-Signature", defaultValue = "") String signature,
                                       @RequestBody byte[] body) {
        return Map.of("status", payments.handle(signature, body));
    }
}