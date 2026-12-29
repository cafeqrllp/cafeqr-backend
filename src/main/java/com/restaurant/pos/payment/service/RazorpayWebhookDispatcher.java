package com.restaurant.pos.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.hardwareorder.repository.HardwareOrderRepository;
import com.restaurant.pos.hardwareorder.service.HardwareOrderService;
import com.restaurant.pos.subscription.service.SubscriptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Unified server-to-server webhook processor for Razorpay events
 * (both hardware/software bundle checkouts and in-app SaaS subscriptions).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RazorpayWebhookDispatcher {

    private final RazorpayService razorpayService;
    private final ObjectMapper objectMapper;
    private final SubscriptionService subscriptionService;
    private final HardwareOrderService hardwareOrderService;
    private final HardwareOrderRepository hardwareOrderRepository;

    public boolean processWebhook(String rawBody, String signature) {
        if (!razorpayService.verifyWebhookSignature(rawBody, signature)) {
            return false;
        }

        try {
            JsonNode root = objectMapper.readTree(rawBody);
            String event = root.path("event").asText("");
            if (!"payment.captured".equals(event) && !"order.paid".equals(event)) {
                return true;
            }

            JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
            JsonNode orderEntity = root.path("payload").path("order").path("entity");

            String paymentId = nonBlankOrNull(paymentEntity.path("id").asText(""));
            String orderId = nonBlankOrNull(paymentEntity.path("order_id").asText(""));
            if (orderId == null) {
                orderId = nonBlankOrNull(orderEntity.path("id").asText(""));
            }

            JsonNode notes = (paymentEntity.has("notes") && paymentEntity.get("notes").isObject())
                    ? paymentEntity.get("notes")
                    : orderEntity.path("notes");

            long amount = paymentEntity.path("amount").asLong(0L);
            if (amount <= 0L) {
                amount = orderEntity.path("amount").asLong(0L);
            }
            String currency = nonBlankOrNull(paymentEntity.path("currency").asText(""));
            if (currency == null) {
                currency = nonBlankOrNull(orderEntity.path("currency").asText(""));
            }
            if (currency == null) {
                currency = "INR";
            }

            String purpose = notes.path("purpose").asText("");
            String orderType = notes.path("type").asText("");

            if ("subscription".equals(purpose) && notes.hasNonNull("client_id")) {
                UUID clientId = UUID.fromString(notes.path("client_id").asText());
                subscriptionService.activateFromWebhook(clientId, notes, paymentId, orderId, amount, currency);
                return true;
            }

            boolean isHardwareOrder = "hardware_bundle_order".equals(orderType)
                    || (orderId != null && hardwareOrderRepository.findByRazorpayOrderId(orderId).isPresent());
            if (isHardwareOrder && orderId != null && paymentId != null) {
                hardwareOrderService.handleWebhookCapture(orderId, paymentId, amount, currency);
                return true;
            }

            log.info("Razorpay {} webhook ignored (no matching order handler) orderId={} paymentId={}", event, orderId, paymentId);
            return true;
        } catch (Exception ex) {
            log.error("Failed to process Razorpay webhook payload: {}", ex.getMessage(), ex);
            throw new IllegalStateException("Webhook processing failed", ex);
        }
    }

    private String nonBlankOrNull(String value) {
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }
}
