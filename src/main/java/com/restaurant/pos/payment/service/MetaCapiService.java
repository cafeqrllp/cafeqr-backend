package com.restaurant.pos.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.hardwareorder.domain.HardwareOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dispatches server-side Meta Conversions API (CAPI) Purchase events when a Razorpay
 * checkout order is confirmed PAID. Uses razorpayOrderId as event_id so Meta automatically
 * deduplicates against the browser Pixel Purchase event from landing/src/utils/analytics.ts.
 */
@Slf4j
@Service
public class MetaCapiService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Value("${integrations.meta-capi.enabled:false}")
    private boolean enabled;

    @Value("${integrations.meta-capi.dataset-id:}")
    private String datasetId;

    @Value("${integrations.meta-capi.access-token:}")
    private String accessToken;

    @Value("${integrations.meta-capi.api-version:v22.0}")
    private String apiVersion;

    @Value("${integrations.meta-capi.test-event-code:}")
    private String testEventCode;

    @Value("${integrations.meta-capi.event-source-url:https://www.cafeqr.in/}")
    private String eventSourceUrl;

    @Autowired
    public MetaCapiService(ObjectMapper objectMapper) {
        this(objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build());
    }

    MetaCapiService(ObjectMapper objectMapper, HttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Async
    public void sendPurchaseAsync(HardwareOrder order) {
        sendPurchase(order, null, null, null, null);
    }

    @Async
    public void sendPurchaseAsync(HardwareOrder order, String fbp, String fbc, String clientIp, String userAgent) {
        sendPurchase(order, fbp, fbc, clientIp, userAgent);
    }

    @Async
    public void sendCrmPurchaseAsync(
            String eventId,
            long amountPaise,
            String currency,
            String name,
            String email,
            String phone,
            String city,
            String contentName) {
        sendCrmPurchase(eventId, amountPaise, currency, name, email, phone, city, contentName, null, null);
    }

    @Async
    public void sendCrmPurchaseAsync(
            String eventId,
            long amountPaise,
            String currency,
            String name,
            String email,
            String phone,
            String city,
            String contentName,
            String fbp,
            String fbc) {
        sendCrmPurchase(eventId, amountPaise, currency, name, email, phone, city, contentName, fbp, fbc);
    }

    void sendPurchase(HardwareOrder order) {
        sendPurchase(order, null, null, null, null);
    }

    void sendPurchase(HardwareOrder order, String fbp, String fbc, String clientIp, String userAgent) {
        if (order == null || !enabled || isBlank(datasetId) || isBlank(accessToken)) {
            return;
        }
        sendPayload(
                order.getRazorpayOrderId(),
                buildPurchasePayload(order, Instant.now().getEpochSecond(), fbp, fbc, clientIp, userAgent)
        );
    }

    void sendCrmPurchase(
            String eventId,
            long amountPaise,
            String currency,
            String name,
            String email,
            String phone,
            String city,
            String contentName,
            String fbp,
            String fbc) {
        if (amountPaise <= 0 || !enabled || isBlank(datasetId) || isBlank(accessToken)) {
            return;
        }
        if (isBlank(email) && isBlank(phone)) {
            log.warn("Meta CAPI CRM Purchase skipped for eventId={}: missing email and phone", eventId);
            return;
        }
        sendPayload(
                eventId,
                buildCrmPurchasePayload(
                        eventId, amountPaise, currency, name, email, phone, city, contentName, Instant.now().getEpochSecond(), fbp, fbc)
        );
    }

    private void sendPayload(String refId, Map<String, Object> payload) {
        try {
            String version = isBlank(apiVersion) ? "v22.0" : apiVersion.trim();
            String endpoint = "https://graph.facebook.com/" + version + "/" + datasetId.trim() + "/events";
            String body = objectMapper.writeValueAsString(payload);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                log.info("Meta CAPI Purchase dispatched for refId={} status={}", refId, response.statusCode());
            } else {
                log.warn("Meta CAPI Purchase failed for refId={} status={} body={}",
                        refId, response.statusCode(), response.body());
            }
        } catch (Exception ex) {
            log.warn("Meta CAPI Purchase error for refId={}: {}", refId, ex.getMessage());
        }
    }

    Map<String, Object> buildPurchasePayload(HardwareOrder order, long eventTimeEpochSeconds) {
        return buildPurchasePayload(order, eventTimeEpochSeconds, null, null, null, null);
    }

    Map<String, Object> buildPurchasePayload(
            HardwareOrder order,
            long eventTimeEpochSeconds,
            String fbp,
            String fbc,
            String clientIp,
            String userAgent) {
        Map<String, Object> userData = new LinkedHashMap<>();
        putHashed(userData, "em", normalizeText(order.getCustomerEmail()));
        putHashed(userData, "ph", normalizeDigits(order.getCustomerPhone(), order.getCurrency()));
        putHashed(userData, "fn", normalizeFirstName(order.getCustomerName()));
        putHashed(userData, "ct", normalizeText(order.getCity()));
        putHashed(userData, "zp", normalizeText(order.getPincode()));
        putHashed(userData, "country", normalizeText(order.getCountry()));
        if (!isBlank(fbp)) {
            userData.put("fbp", fbp.trim());
        }
        if (!isBlank(fbc)) {
            userData.put("fbc", fbc.trim());
        }
        if (!isBlank(clientIp)) {
            userData.put("client_ip_address", clientIp.trim());
        }
        if (!isBlank(userAgent)) {
            userData.put("client_user_agent", userAgent.trim());
        }

        Map<String, Object> customData = new LinkedHashMap<>();
        customData.put("currency", isBlank(order.getCurrency()) ? "INR" : order.getCurrency().trim().toUpperCase(Locale.ROOT));
        customData.put("value", BigDecimal.valueOf(order.getAmountPaise(), 2));
        customData.put("content_name", isBlank(order.getPlanId()) ? "Cafe QR Plan" : order.getPlanId().trim());
        customData.put("content_type", "product");
        if (!isBlank(order.getRazorpayOrderId())) {
            customData.put("order_id", order.getRazorpayOrderId().trim());
        }

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("event_name", "Purchase");
        event.put("event_time", eventTimeEpochSeconds);
        event.put("action_source", "website");
        event.put("event_source_url", isBlank(eventSourceUrl) ? "https://www.cafeqr.in/" : eventSourceUrl.trim());
        if (!isBlank(order.getRazorpayOrderId())) {
            event.put("event_id", order.getRazorpayOrderId().trim());
        }
        event.put("user_data", userData);
        event.put("custom_data", customData);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("data", List.of(event));
        root.put("access_token", accessToken.trim());
        if (!isBlank(testEventCode)) {
            root.put("test_event_code", testEventCode.trim());
        }
        return root;
    }

    Map<String, Object> buildCrmPurchasePayload(
            String eventId,
            long amountPaise,
            String currency,
            String name,
            String email,
            String phone,
            String city,
            String contentName,
            long eventTimeEpochSeconds) {
        return buildCrmPurchasePayload(eventId, amountPaise, currency, name, email, phone, city, contentName, eventTimeEpochSeconds, null, null);
    }

    Map<String, Object> buildCrmPurchasePayload(
            String eventId,
            long amountPaise,
            String currency,
            String name,
            String email,
            String phone,
            String city,
            String contentName,
            long eventTimeEpochSeconds,
            String fbp,
            String fbc) {
        String effectiveCurrency = isBlank(currency) ? "INR" : currency.trim().toUpperCase(Locale.ROOT);
        Map<String, Object> userData = new LinkedHashMap<>();
        putHashed(userData, "em", normalizeText(email));
        putHashed(userData, "ph", normalizeDigits(phone, effectiveCurrency));
        putHashed(userData, "fn", normalizeFirstName(name));
        putHashed(userData, "ln", normalizeLastName(name));
        putHashed(userData, "ct", normalizeText(city));
        if ("INR".equals(effectiveCurrency)) {
            putHashed(userData, "country", "in");
        }
        if (!isBlank(fbp)) {
            userData.put("fbp", fbp.trim());
        }
        if (!isBlank(fbc)) {
            userData.put("fbc", fbc.trim());
        }

        Map<String, Object> customData = new LinkedHashMap<>();
        customData.put("event_source", "crm");
        customData.put("lead_event_source", "Cafe QR CRM");
        customData.put("lead_status", "Converted");
        customData.put("currency", effectiveCurrency);
        customData.put("value", BigDecimal.valueOf(amountPaise, 2));
        customData.put("content_name", isBlank(contentName) ? "Cafe QR Base POS" : contentName.trim());
        customData.put("content_type", "product");
        if (!isBlank(eventId)) {
            customData.put("order_id", eventId.trim());
        }

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("event_name", "Purchase");
        event.put("event_time", eventTimeEpochSeconds);
        event.put("action_source", "system_generated");
        if (!isBlank(eventId)) {
            event.put("event_id", eventId.trim());
        }
        event.put("user_data", userData);
        event.put("custom_data", customData);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("data", List.of(event));
        root.put("access_token", accessToken.trim());
        if (!isBlank(testEventCode)) {
            root.put("test_event_code", testEventCode.trim());
        }
        return root;
    }

    private static void putHashed(Map<String, Object> userData, String key, String normalized) {
        if (normalized != null && !normalized.isBlank()) {
            userData.put(key, List.of(sha256Hex(normalized)));
        }
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String normalizeText(String raw) {
        return isBlank(raw) ? null : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeFirstName(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        return raw.trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
    }

    private static String normalizeLastName(String raw) {
        if (isBlank(raw)) {
            return null;
        }
        String[] parts = raw.trim().split("\\s+");
        return parts.length > 1 ? parts[parts.length - 1].toLowerCase(Locale.ROOT) : null;
    }

    private static String normalizeDigits(String raw, String currency) {
        if (isBlank(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        String digits = trimmed.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return null;
        }
        boolean isInr = isBlank(currency) || "INR".equalsIgnoreCase(currency.trim());
        if (!trimmed.startsWith("+") && digits.length() == 10 && isInr) {
            return "91" + digits;
        }
        return digits;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
