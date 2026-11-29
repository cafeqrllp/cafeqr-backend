package com.restaurant.pos.founder.lead.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.founder.lead.dto.FounderLeadDto;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Dispatches real-time Telegram channel notifications for new landing-page
 * client inquiries via the Telegram Bot API.
 */
@Slf4j
@Service
public class LeadTelegramAlertService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Value("${integrations.telegram.enabled:true}")
    private boolean enabled;

    @Value("${integrations.telegram.bot-token:}")
    private String botToken;

    @Value("${integrations.telegram.chat-id:}")
    private String chatId;

    @Value("${integrations.telegram.api-base-url:https://api.telegram.org}")
    private String apiBaseUrl;

    @Autowired
    public LeadTelegramAlertService(ObjectMapper objectMapper) {
        this(objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build());
    }

    LeadTelegramAlertService(ObjectMapper objectMapper, HttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @PostConstruct
    void logConfiguration() {
        log.info("Telegram lead alert configuration loaded. enabled={}, botTokenConfigured={}, chatIdConfigured={}",
                enabled, !LeadAlertFormatter.isBlank(botToken), !LeadAlertFormatter.isBlank(chatId));
    }

    /**
     * Asynchronously posts a formatted HTML alert message to the configured Telegram channel.
     */
    @Async
    public void sendNewLeadAlert(FounderLeadDto lead) {
        if (lead == null || !enabled || LeadAlertFormatter.isBlank(botToken) || LeadAlertFormatter.isBlank(chatId)) {
            return;
        }
        try {
            String base = !LeadAlertFormatter.isBlank(apiBaseUrl)
                    ? apiBaseUrl.trim().replaceAll("/+$", "")
                    : "https://api.telegram.org";
            String endpoint = base + "/bot" + botToken.trim() + "/sendMessage";

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("chat_id", chatId.trim());
            payload.put("text", buildHtmlMessage(lead));
            payload.put("parse_mode", "HTML");
            payload.put("disable_web_page_preview", true);

            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("[Telegram] Lead alert failed for phone={}. status={}, body={}",
                        lead.getPrimaryPhone(), response.statusCode(), response.body());
                return;
            }

            if (!LeadAlertFormatter.isBlank(response.body()) && response.body().trim().startsWith("{")) {
                JsonNode json = objectMapper.readTree(response.body());
                if (json.has("ok") && !json.path("ok").asBoolean(false)) {
                    log.warn("[Telegram] Bot API returned ok=false for phone={}: {}",
                            lead.getPrimaryPhone(), json.path("description").asText("unknown error"));
                    return;
                }
            }

            log.info("[Telegram] Lead alert sent to channel for phone={} (id={})", lead.getPrimaryPhone(), lead.getId());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("[Telegram] Interrupted while sending lead alert for phone={}: {}",
                    lead.getPrimaryPhone(), redactToken(ex.getMessage()));
        } catch (Exception ex) {
            log.warn("[Telegram] Failed to send lead alert for phone={}: {}",
                    lead.getPrimaryPhone(), redactToken(ex.getMessage()));
        }
    }

    String buildHtmlMessage(FounderLeadDto lead) {
        StringBuilder sb = new StringBuilder();
        sb.append("🚀 <b>New CafeQR Demo Request</b>\n\n");
        sb.append("👤 <b>Name:</b> ").append(LeadAlertFormatter.escapeHtml(lead.getName())).append("\n");
        sb.append("🏪 <b>Business:</b> ").append(LeadAlertFormatter.escapeHtml(lead.getBusinessName())).append("\n");
        sb.append("🏷 <b>Type:</b> ").append(LeadAlertFormatter.escapeHtml(LeadAlertFormatter.extractBusinessType(lead.getNotes()))).append("\n");
        sb.append("📞 <b>Phone:</b> <code>").append(LeadAlertFormatter.escapeHtml(lead.getPrimaryPhone())).append("</code>\n");
        sb.append("📍 <b>City:</b> ").append(LeadAlertFormatter.escapeHtml(lead.getCity())).append("\n");
        sb.append("📌 <b>Source:</b> ").append(LeadAlertFormatter.escapeHtml(lead.getSource())).append("\n");
        sb.append("📊 <b>Status:</b> ").append(LeadAlertFormatter.escapeHtml(lead.getStatus())).append("\n");
        sb.append("🕒 <b>Time:</b> ").append(LeadAlertFormatter.formatTelegramTimestamp(lead));

        String truncatedNotes = LeadAlertFormatter.truncateNotes(lead.getNotes());
        if (!"N/A".equals(truncatedNotes)) {
            sb.append("\n📝 <b>Notes:</b> ").append(LeadAlertFormatter.escapeHtml(truncatedNotes));
        }

        String waUrl = LeadAlertFormatter.buildWhatsAppUrl(lead.getPrimaryPhone());
        if (waUrl != null) {
            sb.append("\n\n💬 <a href=\"").append(waUrl).append("\">Chat on WhatsApp</a>");
        }
        return sb.toString();
    }

    private String redactToken(String message) {
        if (message == null || LeadAlertFormatter.isBlank(botToken)) {
            return message;
        }
        return message.replace(botToken.trim(), "***");
    }
}
