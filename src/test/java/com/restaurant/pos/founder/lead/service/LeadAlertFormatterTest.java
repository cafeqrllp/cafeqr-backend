package com.restaurant.pos.founder.lead.service;

import com.restaurant.pos.founder.lead.dto.FounderLeadDto;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class LeadAlertFormatterTest {

    @Test
    void extractBusinessType_parsesVerticalBeforePipe() {
        String notes = "Business Type: Cafe & QSR | Requested from landing page Contact for Demo section";
        assertThat(LeadAlertFormatter.extractBusinessType(notes)).isEqualTo("Cafe & QSR");
    }

    @Test
    void extractBusinessType_handlesMissingOrBlankNotes() {
        assertThat(LeadAlertFormatter.extractBusinessType(null)).isEqualTo("N/A");
        assertThat(LeadAlertFormatter.extractBusinessType("   ")).isEqualTo("N/A");
        assertThat(LeadAlertFormatter.extractBusinessType("Walk-in demo request")).isEqualTo("N/A");
    }

    @Test
    void timestampFormatting_convertsUtcToIst() {
        FounderLeadDto lead = FounderLeadDto.builder()
                .createdAt(LocalDateTime.of(2026, 11, 29, 0, 0, 0))
                .build();

        assertThat(LeadAlertFormatter.formatSheetTimestamp(lead)).isEqualTo("2026-11-29 05:30:00");
        assertThat(LeadAlertFormatter.formatTelegramTimestamp(lead)).isEqualTo("29 Nov 2026, 05:30 AM IST");
    }

    @Test
    void escapeHtml_escapesSpecialCharactersAndHandlesBlanks() {
        assertThat(LeadAlertFormatter.escapeHtml("  Tea & <Bites>  ")).isEqualTo("Tea &amp; &lt;Bites&gt;");
        assertThat(LeadAlertFormatter.escapeHtml(null)).isEqualTo("N/A");
        assertThat(LeadAlertFormatter.escapeHtml("  ")).isEqualTo("N/A");
    }

    @Test
    void sanitizeSheetCell_guardsFormulaPrefixes() {
        assertThat(LeadAlertFormatter.sanitizeSheetCell("=HYPERLINK(\"http://evil\")")).startsWith("'=HYPERLINK");
        assertThat(LeadAlertFormatter.sanitizeSheetCell("+1234")).isEqualTo("'+1234");
        assertThat(LeadAlertFormatter.sanitizeSheetCell("-cmd")).isEqualTo("'-cmd");
        assertThat(LeadAlertFormatter.sanitizeSheetCell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(LeadAlertFormatter.sanitizeSheetCell("Urban Roast Cafe")).isEqualTo("Urban Roast Cafe");
        assertThat(LeadAlertFormatter.sanitizeSheetCell(null)).isEmpty();
    }

    @Test
    void buildWhatsAppUrl_normalizesIndianAndInternationalDigits() {
        assertThat(LeadAlertFormatter.buildWhatsAppUrl("9876543210")).isEqualTo("https://wa.me/919876543210");
        assertThat(LeadAlertFormatter.buildWhatsAppUrl("+91 98765-43210")).isEqualTo("https://wa.me/919876543210");
        assertThat(LeadAlertFormatter.buildWhatsAppUrl("12345")).isNull();
        assertThat(LeadAlertFormatter.buildWhatsAppUrl(null)).isNull();
    }

    @Test
    void truncateNotes_limitsLongStrings() {
        String longText = "a".repeat(550);
        String truncated = LeadAlertFormatter.truncateNotes(longText);
        assertThat(truncated).hasSize(503).endsWith("...");
    }
}
