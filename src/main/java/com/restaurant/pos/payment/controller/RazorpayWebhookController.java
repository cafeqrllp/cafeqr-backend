package com.restaurant.pos.payment.controller;

import com.restaurant.pos.payment.service.RazorpayWebhookDispatcher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RazorpayWebhookController {

    private final RazorpayWebhookDispatcher webhookDispatcher;

    @PostMapping("/api/v1/public/razorpay/webhook")
    public ResponseEntity<String> handleWebhook(
            @RequestBody String rawBody,
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        if (!webhookDispatcher.processWebhook(rawBody, signature)) {
            return ResponseEntity.badRequest().body("Invalid signature");
        }
        return ResponseEntity.ok("OK");
    }
}
