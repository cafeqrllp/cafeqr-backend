package com.restaurant.pos.founder.lead.controller;

import com.restaurant.pos.auth.service.EmailService;
import com.restaurant.pos.common.dto.ApiResponse;
import com.restaurant.pos.founder.lead.dto.FounderLeadDto;
import com.restaurant.pos.founder.lead.service.FounderLeadService;
import com.restaurant.pos.founder.lead.service.LeadGoogleSheetsService;
import com.restaurant.pos.founder.lead.service.LeadTelegramAlertService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PublicLeadControllerTest {

    private FounderLeadService leadService;
    private EmailService emailService;
    private LeadGoogleSheetsService leadGoogleSheetsService;
    private LeadTelegramAlertService leadTelegramAlertService;
    private PublicLeadController controller;

    @BeforeEach
    void setUp() {
        leadService = mock(FounderLeadService.class);
        emailService = mock(EmailService.class);
        leadGoogleSheetsService = mock(LeadGoogleSheetsService.class);
        leadTelegramAlertService = mock(LeadTelegramAlertService.class);
        controller = new PublicLeadController(leadService, emailService, leadGoogleSheetsService, leadTelegramAlertService);
    }

    @Test
    void submitPublicInquiry_savesLeadAndDispatchesAllThreeAlerts() {
        PublicLeadController.PublicLeadInquiryRequest req = new PublicLeadController.PublicLeadInquiryRequest();
        req.setName("Riyas Mohammed");
        req.setBusinessName("Urban Roast Cafe");
        req.setPhone("9876543210");
        req.setCity("Thrissur");
        req.setSource("LANDING_PAGE_DEMO_FORM");
        req.setNotes("Business Type: Cafe & QSR | Requested from landing page Contact for Demo section");

        FounderLeadDto created = FounderLeadDto.builder()
                .id(UUID.randomUUID())
                .name("Riyas Mohammed")
                .businessName("Urban Roast Cafe")
                .primaryPhone("9876543210")
                .city("Thrissur")
                .source("LANDING_PAGE_DEMO_FORM")
                .status("NEW_INQUIRY")
                .notes(req.getNotes())
                .createdAt(LocalDateTime.now())
                .build();
        when(leadService.createLead(any(FounderLeadDto.class))).thenReturn(created);

        ResponseEntity<?> response = controller.submitPublicInquiry(req);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        ApiResponse<FounderLeadDto> body = (ApiResponse<FounderLeadDto>) response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.isSuccess()).isTrue();
        assertThat(body.getData()).isEqualTo(created);

        verify(emailService).sendLeadInquiryAlert(
                "Riyas Mohammed", "Urban Roast Cafe", "9876543210", "Thrissur", req.getNotes());
        verify(leadGoogleSheetsService).appendLeadRow(created);
        verify(leadTelegramAlertService).sendNewLeadAlert(created);
    }

    @Test
    void submitPublicInquiry_stillReturnsOkIfNotificationsThrowSynchronously() {
        PublicLeadController.PublicLeadInquiryRequest req = new PublicLeadController.PublicLeadInquiryRequest();
        req.setName("Riyas");
        req.setBusinessName("Cafe Demo");
        req.setPhone("9876543210");
        req.setCity("Kochi");

        FounderLeadDto created = FounderLeadDto.builder()
                .id(UUID.randomUUID())
                .name("Riyas")
                .businessName("Cafe Demo")
                .primaryPhone("9876543210")
                .city("Kochi")
                .source("WEBSITE")
                .status("NEW_INQUIRY")
                .build();
        when(leadService.createLead(any(FounderLeadDto.class))).thenReturn(created);
        doThrow(new RuntimeException("mail down")).when(emailService).sendLeadInquiryAlert(any(), any(), any(), any(), any());
        doThrow(new RuntimeException("sheets down")).when(leadGoogleSheetsService).appendLeadRow(any());
        doThrow(new RuntimeException("telegram down")).when(leadTelegramAlertService).sendNewLeadAlert(any());

        ResponseEntity<?> response = controller.submitPublicInquiry(req);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(leadGoogleSheetsService).appendLeadRow(created);
        verify(leadTelegramAlertService).sendNewLeadAlert(created);
    }

    @Test
    void autoCaptureFromWhatsApp_doesNotTriggerLandingFormAlerts() {
        PublicLeadController.WhatsAppAutoCaptureRequest req = new PublicLeadController.WhatsAppAutoCaptureRequest();
        req.setSenderPhone("9876543210");
        req.setPushName("Alex");
        req.setMessageText("Hi");

        FounderLeadDto lead = FounderLeadDto.builder().id(UUID.randomUUID()).primaryPhone("9876543210").build();
        when(leadService.autoCaptureLeadFromWhatsApp("9876543210", "Alex", "Hi")).thenReturn(lead);

        ResponseEntity<?> response = controller.autoCaptureFromWhatsApp(req);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verifyNoInteractions(emailService, leadGoogleSheetsService, leadTelegramAlertService);
    }
}
