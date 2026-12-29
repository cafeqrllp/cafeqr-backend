package com.restaurant.pos.payment.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.hardwareorder.repository.HardwareOrderRepository;
import com.restaurant.pos.hardwareorder.service.HardwareOrderService;
import com.restaurant.pos.payment.service.RazorpayService;
import com.restaurant.pos.payment.service.RazorpayWebhookDispatcher;
import com.restaurant.pos.subscription.service.SubscriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RazorpayWebhookControllerTest {

    private static final String TEST_SECRET = "whsec_test_secret_123";

    private RazorpayService razorpayService;
    private SubscriptionService subscriptionService;
    private HardwareOrderService hardwareOrderService;
    private HardwareOrderRepository hardwareOrderRepository;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        razorpayService = new RazorpayService(new ObjectMapper());
        ReflectionTestUtils.setField(razorpayService, "webhookSecret", TEST_SECRET);
        ReflectionTestUtils.setField(razorpayService, "activeProfiles", "prod");

        subscriptionService = mock(SubscriptionService.class);
        hardwareOrderService = mock(HardwareOrderService.class);
        hardwareOrderRepository = mock(HardwareOrderRepository.class);

        RazorpayWebhookDispatcher dispatcher = new RazorpayWebhookDispatcher(
                razorpayService,
                new ObjectMapper(),
                subscriptionService,
                hardwareOrderService,
                hardwareOrderRepository
        );
        RazorpayWebhookController controller = new RazorpayWebhookController(dispatcher);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void verifyWebhookSignature_failsClosedInProdWhenSecretBlank() {
        RazorpayService svc = new RazorpayService(new ObjectMapper());
        ReflectionTestUtils.setField(svc, "webhookSecret", "");
        ReflectionTestUtils.setField(svc, "activeProfiles", "prod");
        assertThat(svc.verifyWebhookSignature("{}", "")).isFalse();

        ReflectionTestUtils.setField(svc, "activeProfiles", "local");
        assertThat(svc.verifyWebhookSignature("{}", "")).isTrue();
    }

    @Test
    void handleWebhook_rejectsInvalidSignature() throws Exception {
        mockMvc.perform(post("/api/v1/public/razorpay/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", "bad_sig")
                        .content("{\"event\":\"payment.captured\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(hardwareOrderService, subscriptionService);
    }

    @Test
    void handleWebhook_dispatchesHardwareOrderPaidEvent() throws Exception {
        String payload = """
                {
                  "event": "order.paid",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_global_1",
                        "order_id": "order_global_1",
                        "amount": 3200,
                        "currency": "USD",
                        "notes": { "type": "hardware_bundle_order" }
                      }
                    },
                    "order": {
                      "entity": {
                        "id": "order_global_1",
                        "amount": 3200,
                        "currency": "USD"
                      }
                    }
                  }
                }
                """;
        String sig = hmacSha256(payload, TEST_SECRET);

        mockMvc.perform(post("/api/v1/public/razorpay/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", sig)
                        .content(payload))
                .andExpect(status().isOk());

        verify(hardwareOrderService).handleWebhookCapture("order_global_1", "pay_global_1", 3200L, "USD");
    }

    @Test
    void handleWebhook_dispatchesSubscriptionEvent() throws Exception {
        UUID clientId = UUID.randomUUID();
        String payload = String.format("""
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_sub_1",
                        "order_id": "order_sub_1",
                        "amount": 99900,
                        "currency": "INR",
                        "notes": { "purpose": "subscription", "client_id": "%s" }
                      }
                    }
                  }
                }
                """, clientId);
        String sig = hmacSha256(payload, TEST_SECRET);

        mockMvc.perform(post("/api/v1/public/razorpay/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", sig)
                        .content(payload))
                .andExpect(status().isOk());

        verify(subscriptionService).activateFromWebhook(eq(clientId), any(JsonNode.class), eq("pay_sub_1"), eq("order_sub_1"), eq(99900L), eq("INR"));
    }

    private String hmacSha256(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
