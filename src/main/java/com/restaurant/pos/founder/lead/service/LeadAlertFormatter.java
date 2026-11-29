package com.restaurant.pos.founder.lead.service;

import com.restaurant.pos.founder.lead.dto.FounderLeadDto;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Shared formatting, extraction, and sanitization helpers for lead notifications
 * dispatched to Google Sheets and Telegram.
 */
final class LeadAlertFormatter {

    static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");
    private static final ZoneId UTC_ZONE = ZoneId.of("UTC");
    private static final DateTimeFormatter SHEET_TIMESTAMP_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH);
    private static final DateTimeFormatter TELEGRAM_TIMESTAMP_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a 'IST'", Locale.ENGLISH);
    private static final int MAX_NOTES_LENGTH = 500;

    private LeadAlertFormatter() {
    }

    static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    static ZonedDateTime resolveIstTimestamp(FounderLeadDto lead) {
        if (lead != null && lead.getCreatedAt() != null) {
            return lead.getCreatedAt().atZone(UTC_ZONE).withZoneSameInstant(IST_ZONE);
        }
        return Instant.now().atZone(IST_ZONE);
    }

    static String formatSheetTimestamp(FounderLeadDto lead) {
        return resolveIstTimestamp(lead).format(SHEET_TIMESTAMP_FMT);
    }

    static String formatTelegramTimestamp(FounderLeadDto lead) {
        return resolveIstTimestamp(lead).format(TELEGRAM_TIMESTAMP_FMT);
    }

    static String extractBusinessType(String notes) {
        if (isBlank(notes)) {
            return "N/A";
        }
        String prefix = "Business Type:";
        int idx = notes.indexOf(prefix);
        if (idx < 0) {
            return "N/A";
        }
        String remainder = notes.substring(idx + prefix.length()).trim();
        int pipeIdx = remainder.indexOf('|');
        String extracted = (pipeIdx >= 0 ? remainder.substring(0, pipeIdx) : remainder).trim();
        return extracted.isEmpty() ? "N/A" : extracted;
    }

    static String buildWhatsAppUrl(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.length() == 10) {
            return "https://wa.me/91" + digits;
        }
        if (digits.length() >= 11 && digits.length() <= 15) {
            return "https://wa.me/" + digits;
        }
        return null;
    }

    static String escapeHtml(String value) {
        if (isBlank(value)) {
            return "N/A";
        }
        return value.trim()
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    static String sanitizeSheetCell(String value) {
        if (isBlank(value)) {
            return "";
        }
        String trimmed = value.trim();
        char first = trimmed.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + trimmed;
        }
        return trimmed;
    }

    static String truncateNotes(String notes) {
        if (isBlank(notes)) {
            return "N/A";
        }
        String trimmed = notes.trim();
        if (trimmed.length() <= MAX_NOTES_LENGTH) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_NOTES_LENGTH) + "...";
    }
}
