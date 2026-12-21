package com.restaurant.pos.auth;

import java.util.Locale;
import java.util.Set;

/**
 * Policy for short-lived public self-serve demo tokens (scope = demo:sandbox, demo1@cafeqr.in).
 * Allows full POS test-drive (orders, purchases, expenses, inventory, KOT, credit ledger,
 * printing, tables, reports, and configurations) inside the isolated demo tenant while blocking
 * account-takeover, billing, backup, email-relay, and messaging abuse.
 */
public final class DemoTokenPolicy {

    private static final Set<String> READ_ONLY_METHODS = Set.of("GET", "HEAD");
    private static final Set<String> SAFE_AUTH_POSTS = Set.of(
            "/api/v1/auth/logout",
            "/api/v1/auth/demo-session"
    );
    private static final Set<String> SAFE_USER_GETS = Set.of("/api/v1/users/me", "/api/v1/users/menus");
    private static final Set<String> SAFE_ROLE_GETS = Set.of(
            "/api/v1/roles",
            "/api/v1/roles/permissions",
            "/api/v1/roles/menus"
    );

    private DemoTokenPolicy() {
    }

    public static boolean isAllowed(String method, String rawPath) {
        if (method == null || rawPath == null || rawPath.isBlank()) {
            return false;
        }
        String normalized = normalize(rawPath);
        if (normalized == null) {
            return false;
        }
        String upperMethod = method.toUpperCase(Locale.ROOT);
        boolean isRead = READ_ONLY_METHODS.contains(upperMethod);

        if (equalsOrUnder(normalized, "/api/v1/auth")) {
            return "POST".equals(upperMethod) && SAFE_AUTH_POSTS.contains(normalized);
        }
        if (equalsOrUnder(normalized, "/api/v1/users")) {
            return isRead && SAFE_USER_GETS.contains(normalized);
        }
        if (equalsOrUnder(normalized, "/api/v1/roles")) {
            return isRead && SAFE_ROLE_GETS.contains(normalized);
        }
        if (equalsOrUnder(normalized, "/api/v1/clients")) {
            return isRead && "/api/v1/clients/me".equals(normalized);
        }
        if (equalsOrUnder(normalized, "/api/v1/organizations")) {
            return isRead;
        }
        if (equalsOrUnder(normalized, "/api/v1/subscription")) {
            return isRead && "/api/v1/subscription/status".equals(normalized);
        }
        if (equalsOrUnder(normalized, "/api/v1/backups")
                || equalsOrUnder(normalized, "/api/v1/backup-settings")
                || equalsOrUnder(normalized, "/api/v1/founder")
                || equalsOrUnder(normalized, "/api/v1/debug")
                || equalsOrUnder(normalized, "/api/v1/ai")
                || equalsOrUnder(normalized, "/api/v1/whatsapp")) {
            return false;
        }
        if (normalized.startsWith("/api/v1/tables/") && normalized.endsWith("/send-qr")) {
            return false;
        }
        return true;
    }

    private static String normalize(String path) {
        String lower = path.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("..") || lower.contains("\\") || lower.contains(";") || lower.indexOf('\0') >= 0
                || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) {
            return null;
        }
        while (lower.contains("//")) {
            lower = lower.replace("//", "/");
        }
        if (lower.length() > 1 && lower.endsWith("/")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        return lower;
    }

    private static boolean equalsOrUnder(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
