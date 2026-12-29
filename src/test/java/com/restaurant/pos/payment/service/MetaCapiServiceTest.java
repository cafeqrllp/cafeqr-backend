package com.restaurant.pos.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.hardwareorder.domain.HardwareOrder;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class MetaCapiServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void buildPurchasePayloadUsesOrderIdForDeduplicationAndHashesPii() {
        HttpClient client = mock(HttpClient.class);
        MetaCapiService service = new MetaCapiService(new ObjectMapper(), client);
        ReflectionTestUtils.setField(service, "accessToken", "test-token");
        ReflectionTestUtils.setField(service, "eventSourceUrl", "https://www.cafeqr.in/");

        HardwareOrder order = HardwareOrder.builder()
                .planId("PRO")
                .customerName("Arun Kumar")
                .customerEmail(" Arun@Example.com ")
                .customerPhone("+91 98765 43210")
                .city("Kochi")
                .pincode("682001")
                .currency("INR")
                .amountPaise(799900L)
                .razorpayOrderId("order_RZP123")
                .build();

        Map<String, Object> root = service.buildPurchasePayload(order, 1734600000L);
        assertThat(root).containsEntry("access_token", "test-token");
        assertThat(root).doesNotContainKey("test_event_code");

        List<Map<String, Object>> data = (List<Map<String, Object>>) root.get("data");
        assertThat(data).hasSize(1);
        Map<String, Object> event = data.get(0);
        assertThat(event)
                .containsEntry("event_name", "Purchase")
                .containsEntry("event_time", 1734600000L)
                .containsEntry("event_id", "order_RZP123")
                .containsEntry("action_source", "website")
                .containsEntry("event_source_url", "https://www.cafeqr.in/");

        Map<String, Object> userData = (Map<String, Object>) event.get("user_data");
        assertThat((List<String>) userData.get("em")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("ph")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("fn")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("country")).first().asString().hasSize(64);

        Map<String, Object> customData = (Map<String, Object>) event.get("custom_data");
        assertThat(customData)
                .containsEntry("currency", "INR")
                .containsEntry("content_name", "PRO")
                .containsEntry("order_id", "order_RZP123");
        assertThat((BigDecimal) customData.get("value")).isEqualByComparingTo("7999.00");
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildPurchasePayloadIncludesEmqFieldsAndNormalizesInternationalPhone() {
        HttpClient client = mock(HttpClient.class);
        MetaCapiService service = new MetaCapiService(new ObjectMapper(), client);
        ReflectionTestUtils.setField(service, "accessToken", "test-token");
        ReflectionTestUtils.setField(service, "eventSourceUrl", "https://www.cafeqr.in/");

        HardwareOrder order = HardwareOrder.builder()
                .planId("SOFTWARE_ONLY")
                .customerName("Ahmed Waheed")
                .customerEmail("ahmed@example.com")
                .customerPhone("+9607332764")
                .city("Male")
                .country("MV")
                .currency("USD")
                .amountPaise(3200L)
                .razorpayOrderId("order_MV123")
                .build();

        Map<String, Object> root = service.buildPurchasePayload(
                order, 1734600000L, "fb.1.1734600000.123", "fb.1.1734600000.abc", "203.0.113.10", "Mozilla/5.0");
        List<Map<String, Object>> data = (List<Map<String, Object>>) root.get("data");
        Map<String, Object> userData = (Map<String, Object>) data.get(0).get("user_data");
        assertThat(userData)
                .containsEntry("fbp", "fb.1.1734600000.123")
                .containsEntry("fbc", "fb.1.1734600000.abc")
                .containsEntry("client_ip_address", "203.0.113.10")
                .containsEntry("client_user_agent", "Mozilla/5.0");
        assertThat((List<String>) userData.get("country")).first().asString().hasSize(64);
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildCrmPurchasePayloadUsesSystemGeneratedSourceAndIncludesFbpFbc() {
        HttpClient client = mock(HttpClient.class);
        MetaCapiService service = new MetaCapiService(new ObjectMapper(), client);
        ReflectionTestUtils.setField(service, "accessToken", "test-token");

        Map<String, Object> root = service.buildCrmPurchasePayload(
                "CQ-INV-00042",
                349600L,
                "INR",
                "Shafeek Khan",
                "Shafeek@Nilkamlhotel.in",
                "8275746501",
                "Nasik",
                "KOT, CREDIT_LEDGER",
                1734860000L,
                "fb.1.1734860000.123",
                "fb.1.1734860000.abc");

        Map<String, Object> event = ((List<Map<String, Object>>) root.get("data")).get(0);
        assertThat(event)
                .containsEntry("event_name", "Purchase")
                .containsEntry("event_id", "CQ-INV-00042")
                .containsEntry("action_source", "system_generated")
                .containsEntry("event_time", 1734860000L);

        Map<String, Object> userData = (Map<String, Object>) event.get("user_data");
        assertThat((List<String>) userData.get("ph")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("em")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("fn")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("ln")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("ct")).first().asString().hasSize(64);
        assertThat((List<String>) userData.get("country")).first().asString().hasSize(64);
        assertThat(userData)
                .containsEntry("fbp", "fb.1.1734860000.123")
                .containsEntry("fbc", "fb.1.1734860000.abc");

        Map<String, Object> customData = (Map<String, Object>) event.get("custom_data");
        assertThat(customData)
                .containsEntry("event_source", "crm")
                .containsEntry("lead_event_source", "Cafe QR CRM")
                .containsEntry("lead_status", "Converted")
                .containsEntry("currency", "INR")
                .containsEntry("order_id", "CQ-INV-00042");
        assertThat((BigDecimal) customData.get("value")).isEqualByComparingTo("3496.00");
    }

    @Test
    void skipsHttpCallWhenDisabled() {
        HttpClient client = mock(HttpClient.class);
        MetaCapiService service = new MetaCapiService(new ObjectMapper(), client);
        ReflectionTestUtils.setField(service, "enabled", false);

        service.sendPurchase(HardwareOrder.builder().razorpayOrderId("order_1").build());
        verifyNoInteractions(client);
    }
}
