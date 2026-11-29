package com.restaurant.pos.founder.lead.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.founder.lead.dto.FounderLeadDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LeadGoogleSheetsServiceTest {

    private HttpClient httpClient;
    private ObjectMapper objectMapper;
    private LeadGoogleSheetsService service;
    private FounderLeadDto sampleLead;

    @BeforeEach
    void setUp() {
        httpClient = mock(HttpClient.class);
        objectMapper = new ObjectMapper();
        service = new LeadGoogleSheetsService(objectMapper, httpClient);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "webhookUrl", "https://script.google.com/macros/s/test-deploy/exec");
        ReflectionTestUtils.setField(service, "webhookSecret", "super-secret-123");
        ReflectionTestUtils.setField(service, "sheetName", "Leads");

        sampleLead = FounderLeadDto.builder()
                .id(UUID.fromString("11111111-1111-1111-1111-111111111111"))
                .name("=Riyas")
                .businessName("Urban Roast & Co")
                .primaryPhone("9876543210")
                .city("Thrissur")
                .source("LANDING_PAGE_DEMO_FORM")
                .status("NEW_INQUIRY")
                .notes("Business Type: Cafe & QSR | Requested from landing page Contact for Demo section")
                .createdAt(LocalDateTime.of(2026, 11, 29, 0, 0, 0))
                .build();
    }

    @Test
    void appendLeadRow_skipsWhenDisabledOrUnconfigured() throws Exception {
        ReflectionTestUtils.setField(service, "enabled", false);
        service.appendLeadRow(sampleLead);

        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "webhookUrl", "  ");
        service.appendLeadRow(sampleLead);

        verify(httpClient, never()).send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
    }

    @Test
    void appendLeadRow_postsExpectedJsonPayloadAndSanitizesCells() throws Exception {
        @SuppressWarnings("unchecked")
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"ok\":true,\"row\":2}");
        when(httpClient.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(response);

        service.appendLeadRow(sampleLead);

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, times(1)).send(requestCaptor.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());

        HttpRequest sent = requestCaptor.getValue();
        assertThat(sent.uri().toString()).isEqualTo("https://script.google.com/macros/s/test-deploy/exec");
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.headers().firstValue("Content-Type")).contains("application/json");

        JsonNode json = objectMapper.readTree(readBody(sent));
        assertThat(json.path("secret").asText()).isEqualTo("super-secret-123");
        assertThat(json.path("sheetName").asText()).isEqualTo("Leads");
        assertThat(json.path("timestampIst").asText()).isEqualTo("2026-11-29 05:30:00");
        assertThat(json.path("leadId").asText()).isEqualTo("11111111-1111-1111-1111-111111111111");
        assertThat(json.path("name").asText()).isEqualTo("'=Riyas");
        assertThat(json.path("businessName").asText()).isEqualTo("Urban Roast & Co");
        assertThat(json.path("phone").asText()).isEqualTo("9876543210");
        assertThat(json.path("city").asText()).isEqualTo("Thrissur");
        assertThat(json.path("businessType").asText()).isEqualTo("Cafe & QSR");
        assertThat(json.path("source").asText()).isEqualTo("LANDING_PAGE_DEMO_FORM");
        assertThat(json.path("status").asText()).isEqualTo("NEW_INQUIRY");
    }

    @Test
    void appendLeadRow_handlesHttpFailureAndNetworkErrorsGracefully() throws Exception {
        @SuppressWarnings("unchecked")
        HttpResponse<String> errorResponse = mock(HttpResponse.class);
        when(errorResponse.statusCode()).thenReturn(500);
        when(errorResponse.body()).thenReturn("Internal Error");
        when(httpClient.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(errorResponse)
                .thenThrow(new IOException("Connection timed out"));

        assertDoesNotThrow(() -> service.appendLeadRow(sampleLead));
        assertDoesNotThrow(() -> service.appendLeadRow(sampleLead));
        verify(httpClient, times(2)).send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
    }

    private static String readBody(HttpRequest request) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CompletableFuture<Void> done = new CompletableFuture<>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                byte[] bytes = new byte[item.remaining()];
                item.get(bytes);
                out.write(bytes, 0, bytes.length);
            }

            @Override
            public void onError(Throwable throwable) {
                done.completeExceptionally(throwable);
            }

            @Override
            public void onComplete() {
                done.complete(null);
            }
        });
        done.get();
        return out.toString(StandardCharsets.UTF_8);
    }
}
