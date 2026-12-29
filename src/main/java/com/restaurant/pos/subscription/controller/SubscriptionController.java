package com.restaurant.pos.subscription.controller;

import com.restaurant.pos.auth.domain.User;
import com.restaurant.pos.common.dto.ApiResponse;
import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.payment.service.RazorpayWebhookDispatcher;
import com.restaurant.pos.subscription.dto.SubscriptionActivationRequest;
import com.restaurant.pos.subscription.dto.SubscriptionPaymentResponse;
import com.restaurant.pos.subscription.dto.SubscriptionStatusResponse;
import com.restaurant.pos.subscription.service.SubscriptionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class SubscriptionController {

    private final SubscriptionService subscriptionService;
    private final RazorpayWebhookDispatcher webhookDispatcher;

    @GetMapping("/api/v1/subscription/status")
    public ResponseEntity<ApiResponse<SubscriptionStatusResponse>> status(Authentication authentication) {
        UUID clientId = currentClientId(authentication);
        UUID orgId = com.restaurant.pos.common.tenant.TenantContext.getCurrentOrg();
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.getStatus(clientId, orgId)));
    }

    @PostMapping("/api/v1/subscription/create-payment")
    public ResponseEntity<ApiResponse<SubscriptionPaymentResponse>> createPayment(
            Authentication authentication,
            @RequestBody com.restaurant.pos.subscription.dto.SubscriptionPaymentRequest request) {
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.createPayment(currentClientId(authentication), request)));
    }

    @PostMapping("/api/v1/subscription/activate")
    public ResponseEntity<ApiResponse<SubscriptionStatusResponse>> activate(
            Authentication authentication,
            @RequestBody SubscriptionActivationRequest request) {
        return ResponseEntity.ok(ApiResponse.success(subscriptionService.activate(currentClientId(authentication), request)));
    }

    @PostMapping("/api/v1/public/subscription/razorpay-callback-redirect/{clientId}")
    public void razorpayCallbackRedirect(
            @PathVariable UUID clientId,
            @RequestParam("razorpay_order_id") String orderId,
            @RequestParam("razorpay_payment_id") String paymentId,
            @RequestParam("razorpay_signature") String signature,
            @RequestParam("frontend_url") String frontendUrl,
            jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {

        SubscriptionActivationRequest request = new SubscriptionActivationRequest();
        request.setRazorpayOrderId(orderId);
        request.setRazorpayPaymentId(paymentId);
        request.setRazorpaySignature(signature);

        try {
            subscriptionService.activate(clientId, request);
            response.sendRedirect(frontendUrl + "?status=success&payment_id=" + paymentId);
        } catch (Exception e) {
            response.sendRedirect(frontendUrl + "?status=error&message=" + java.net.URLEncoder.encode(e.getMessage(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @PostMapping("/api/v1/public/subscription/webhook")
    public ResponseEntity<String> webhook(
            @RequestBody String rawBody,
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        if (!webhookDispatcher.processWebhook(rawBody, signature)) {
            return ResponseEntity.badRequest().body("Invalid signature");
        }
        return ResponseEntity.ok("OK");
    }

    private UUID currentClientId(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof User user)) {
            throw new BusinessException("Authentication required");
        }
        return user.getClientId();
    }
}
