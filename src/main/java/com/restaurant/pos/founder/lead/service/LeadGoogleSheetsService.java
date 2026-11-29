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
 * Appends newly submitted landing-page client leads to Google Sheets via a
 * Google Apps Script Web App webhook without blocking the public API response.
 */
@Slf4j
@Service
public class LeadGoogleSheetsService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Value("${integrations.google-sheets.enabled:true}")
    private boolean enabled;

    @Value("${integrations.google-sheets.webhook-url:}")
    private String webhookUrl;

    @Value("${integrations.google-sheets.webhook-secret:}")
    private String webhookSecret;

    @Value("${integrations.google-sheets.sheet-name:Leads}")
    private String sheetName;

    @Autowired
    public LeadGoogleSheetsService(ObjectMapper objectMapper) {
        this(objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                // Apps Script Web Apps respond to POST with a 302 redirect to script.googleusercontent.com.
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build());
    }

    LeadGoogleSheetsService(ObjectMapper objectMapper, HttpClient httpClient) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @PostConstruct
    void logConfiguration() {
        log.info("Google Sheets lead webhook loaded. enabled={}, webhookConfigured={}, secretConfigured={}, sheetName={}",
                enabled, !LeadAlertFormatter.isBlank(webhookUrl), !LeadAlertFormatter.isBlank(webhookSecret), sheetName);
    }

    /**
     * Asynchronously sends the persisted lead payload to the configured Apps Script webhook.
     */
    @Async
    public void appendLeadRow(FounderLeadDto lead) {
        if (lead == null || !enabled || LeadAlertFormatter.isBlank(webhookUrl)) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("secret", webhookSecret != null ? webhookSecret : "");
            payload.put("sheetName", !LeadAlertFormatter.isBlank(sheetName) ? sheetName.trim() : "Leads");
            payload.put("timestampIst", LeadAlertFormatter.formatSheetTimestamp(lead));
            payload.put("leadId", lead.getId() != null ? lead.getId().toString() : "");
            payload.put("name", LeadAlertFormatter.sanitizeSheetCell(lead.getName()));
            payload.put("businessName", LeadAlertFormatter.sanitizeSheetCell(lead.getBusinessName()));
            payload.put("phone", LeadAlertFormatter.sanitizeSheetCell(lead.getPrimaryPhone()));
            payload.put("city", LeadAlertFormatter.sanitizeSheetCell(lead.getCity()));
            payload.put("businessType", LeadAlertFormatter.sanitizeSheetCell(LeadAlertFormatter.extractBusinessType(lead.getNotes())));
            payload.put("source", LeadAlertFormatter.sanitizeSheetCell(lead.getSource()));
            payload.put("status", LeadAlertFormatter.sanitizeSheetCell(lead.getStatus()));
            payload.put("notes", LeadAlertFormatter.sanitizeSheetCell(LeadAlertFormatter.truncateNotes(lead.getNotes())));
            payload.put("email", LeadAlertFormatter.sanitizeSheetCell(lead.getEmail()));

            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(webhookUrl.trim()))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("[GoogleSheets] Lead append failed for phone={}. status={}, body={}",
                        lead.getPrimaryPhone(), response.statusCode(), response.body());
                return;
            }

            if (!LeadAlertFormatter.isBlank(response.body()) && response.body().trim().startsWith("{")) {
                JsonNode json = objectMapper.readTree(response.body());
                if (json.has("ok") && !json.path("ok").asBoolean(false)) {
                    log.warn("[GoogleSheets] Apps Script rejected lead append for phone={}: {}",
                            lead.getPrimaryPhone(), json.path("error").asText("unknown error"));
                    return;
                }
            }

            log.info("[GoogleSheets] Appended lead row for phone={} (id={})", lead.getPrimaryPhone(), lead.getId());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("[GoogleSheets] Interrupted while appending lead phone={}: {}", lead.getPrimaryPhone(), ex.getMessage());
        } catch (Exception ex) {
            log.warn("[GoogleSheets] Failed to append lead phone={}: {}", lead.getPrimaryPhone(), ex.getMessage());
        }
    }
}
