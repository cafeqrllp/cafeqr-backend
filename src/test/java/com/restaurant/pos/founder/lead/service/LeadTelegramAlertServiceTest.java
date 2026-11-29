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

class LeadTelegramAlertServiceTest {

    private HttpClient httpClient;
    private ObjectMapper objectMapper;
    private LeadTelegramAlertService service;
    private FounderLeadDto sampleLead;

    @BeforeEach
    void setUp() {
        httpClient = mock(HttpClient.class);
        objectMapper = new ObjectMapper();
        service = new LeadTelegramAlertService(objectMapper, httpClient);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "botToken", "123456:TEST_BOT_TOKEN");
        ReflectionTestUtils.setField(service, "chatId", "-1001234567890");
        ReflectionTestUtils.setField(service, "apiBaseUrl", "https://api.telegram.org");

        sampleLead = FounderLeadDto.builder()
                .id(UUID.fromString("22222222-2222-2222-2222-222222222222"))
                .name("Riyas <Owner>")
                .businessName("Tea & Bites")
                .primaryPhone("9876543210")
                .city("Kochi, Kerala")
                .source("LANDING_PAGE_DEMO_FORM")
                .status("NEW_INQUIRY")
                .notes("Business Type: Cafe & QSR | Requested from landing page Contact for Demo section")
                .createdAt(LocalDateTime.of(2026, 11, 29, 0, 0, 0))
                .build();
    }

    @Test
    void sendNewLeadAlert_skipsWhenDisabledOrMissingConfig() throws Exception {
        ReflectionTestUtils.setField(service, "enabled", false);
        service.sendNewLeadAlert(sampleLead);

        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "botToken", "");
        service.sendNewLeadAlert(sampleLead);

        ReflectionTestUtils.setField(service, "botToken", "123456:TEST_BOT_TOKEN");
        ReflectionTestUtils.setField(service, "chatId", "  ");
        service.sendNewLeadAlert(sampleLead);

        verify(httpClient, never()).send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());
    }

    @Test
    void sendNewLeadAlert_postsFormattedAndEscapedHtmlMessage() throws Exception {
        @SuppressWarnings("unchecked")
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"ok\":true,\"result\":{\"message_id\":42}}");
        when(httpClient.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(response);

        service.sendNewLeadAlert(sampleLead);

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, times(1)).send(requestCaptor.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any());

        HttpRequest sent = requestCaptor.getValue();
        assertThat(sent.uri().toString()).isEqualTo("https://api.telegram.org/bot123456:TEST_BOT_TOKEN/sendMessage");
        assertThat(sent.method()).isEqualTo("POST");

        JsonNode json = objectMapper.readTree(readBody(sent));
        assertThat(json.path("chat_id").asText()).isEqualTo("-1001234567890");
        assertThat(json.path("parse_mode").asText()).isEqualTo("HTML");
        assertThat(json.path("disable_web_page_preview").asBoolean()).isTrue();

        String text = json.path("text").asText();
        assertThat(text).contains("Riyas &lt;Owner&gt;");
        assertThat(text).contains("Tea &amp; Bites");
        assertThat(text).contains("<b>Type:</b> Cafe &amp; QSR");
        assertThat(text).contains("<code>9876543210</code>");
        assertThat(text).contains("29 Nov 2026, 05:30 AM IST");
        assertThat(text).contains("https://wa.me/919876543210");
    }

    @Test
    void sendNewLeadAlert_handlesTelegramErrorsAndNetworkFailuresGracefully() throws Exception {
        @SuppressWarnings("unchecked")
        HttpResponse<String> errorResponse = mock(HttpResponse.class);
        when(errorResponse.statusCode()).thenReturn(400);
        when(errorResponse.body()).thenReturn("{\"ok\":false,\"description\":\"Bad Request: chat not found\"}");
        when(httpClient.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(errorResponse)
                .thenThrow(new IOException("Connection reset"));

        assertDoesNotThrow(() -> service.sendNewLeadAlert(sampleLead));
        assertDoesNotThrow(() -> service.sendNewLeadAlert(sampleLead));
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
