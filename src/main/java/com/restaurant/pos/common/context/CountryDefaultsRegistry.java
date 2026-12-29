package com.restaurant.pos.common.context;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Canonical registry mapping ISO-2 country codes (and common names/aliases)
 * to phone dial code, default IANA timezone, and local POS Currency Master defaults.
 */
public final class CountryDefaultsRegistry {

    public record CountryDefaults(
            String isoCode,
            String countryName,
            String dialCode,
            String defaultTimezone,
            String currencyCode,
            String currencySymbol,
            String currencyName,
            int decimalPlaces
    ) {}

    public static final CountryDefaults INDIA = new CountryDefaults(
            "IN", "India", "+91", "Asia/Kolkata", "INR", "Rs", "Indian Rupee", 2
    );

    public static final CountryDefaults GLOBAL_FALLBACK = new CountryDefaults(
            "OTHERS", "International", "+", "UTC", "USD", "$", "US Dollar", 2
    );

    private static final List<CountryDefaults> ALL_COUNTRIES = List.of(
            INDIA,
            new CountryDefaults("MV", "Maldives", "+960", "Indian/Maldives", "MVR", "Rf", "Maldivian Rufiyaa", 2),
            new CountryDefaults("AE", "United Arab Emirates", "+971", "Asia/Dubai", "AED", "AED", "UAE Dirham", 2),
            new CountryDefaults("SA", "Saudi Arabia", "+966", "Asia/Riyadh", "SAR", "SAR", "Saudi Riyal", 2),
            new CountryDefaults("QA", "Qatar", "+974", "Asia/Qatar", "QAR", "QAR", "Qatari Riyal", 2),
            new CountryDefaults("OM", "Oman", "+968", "Asia/Muscat", "OMR", "OMR", "Omani Rial", 3),
            new CountryDefaults("KW", "Kuwait", "+965", "Asia/Kuwait", "KWD", "KWD", "Kuwaiti Dinar", 3),
            new CountryDefaults("BH", "Bahrain", "+973", "Asia/Bahrain", "BHD", "BHD", "Bahraini Dinar", 3),
            new CountryDefaults("US", "United States", "+1", "America/New_York", "USD", "$", "US Dollar", 2),
            new CountryDefaults("GB", "United Kingdom", "+44", "Europe/London", "GBP", "£", "British Pound", 2),
            new CountryDefaults("AU", "Australia", "+61", "Australia/Sydney", "AUD", "A$", "Australian Dollar", 2),
            new CountryDefaults("CA", "Canada", "+1", "America/Toronto", "CAD", "C$", "Canadian Dollar", 2),
            new CountryDefaults("SG", "Singapore", "+65", "Asia/Singapore", "SGD", "S$", "Singapore Dollar", 2),
            new CountryDefaults("MY", "Malaysia", "+60", "Asia/Kuala_Lumpur", "MYR", "RM", "Malaysian Ringgit", 2),
            new CountryDefaults("DE", "Germany", "+49", "Europe/Berlin", "EUR", "€", "Euro", 2),
            new CountryDefaults("FR", "France", "+33", "Europe/Paris", "EUR", "€", "Euro", 2),
            new CountryDefaults("IT", "Italy", "+39", "Europe/Rome", "EUR", "€", "Euro", 2),
            new CountryDefaults("ES", "Spain", "+34", "Europe/Madrid", "EUR", "€", "Euro", 2),
            new CountryDefaults("NL", "Netherlands", "+31", "Europe/Amsterdam", "EUR", "€", "Euro", 2),
            new CountryDefaults("CH", "Switzerland", "+41", "Europe/Zurich", "CHF", "CHF", "Swiss Franc", 2),
            new CountryDefaults("JP", "Japan", "+81", "Asia/Tokyo", "JPY", "¥", "Japanese Yen", 0),
            new CountryDefaults("KR", "South Korea", "+82", "Asia/Seoul", "KRW", "₩", "South Korean Won", 0),
            new CountryDefaults("CN", "China", "+86", "Asia/Shanghai", "CNY", "¥", "Chinese Yuan", 2),
            new CountryDefaults("BR", "Brazil", "+55", "America/Sao_Paulo", "BRL", "R$", "Brazilian Real", 2),
            new CountryDefaults("ZA", "South Africa", "+27", "Africa/Johannesburg", "ZAR", "R", "South African Rand", 2),
            new CountryDefaults("NZ", "New Zealand", "+64", "Pacific/Auckland", "NZD", "NZ$", "New Zealand Dollar", 2),
            new CountryDefaults("RU", "Russia", "+7", "Europe/Moscow", "RUB", "₽", "Russian Ruble", 2),
            new CountryDefaults("MX", "Mexico", "+52", "America/Mexico_City", "MXN", "MX$", "Mexican Peso", 2),
            new CountryDefaults("TR", "Turkey", "+90", "Europe/Istanbul", "TRY", "₺", "Turkish Lira", 2),
            new CountryDefaults("ID", "Indonesia", "+62", "Asia/Jakarta", "IDR", "Rp", "Indonesian Rupiah", 0),
            new CountryDefaults("TH", "Thailand", "+66", "Asia/Bangkok", "THB", "฿", "Thai Baht", 2),
            new CountryDefaults("VN", "Vietnam", "+84", "Asia/Ho_Chi_Minh", "VND", "₫", "Vietnamese Dong", 0),
            new CountryDefaults("PH", "Philippines", "+63", "Asia/Manila", "PHP", "₱", "Philippine Peso", 2),
            new CountryDefaults("PK", "Pakistan", "+92", "Asia/Karachi", "PKR", "Rs", "Pakistani Rupee", 2),
            new CountryDefaults("BD", "Bangladesh", "+880", "Asia/Dhaka", "BDT", "৳", "Bangladeshi Taka", 2),
            new CountryDefaults("LK", "Sri Lanka", "+94", "Asia/Colombo", "LKR", "Rs", "Sri Lankan Rupee", 2),
            new CountryDefaults("NP", "Nepal", "+977", "Asia/Kathmandu", "NPR", "Rs", "Nepalese Rupee", 2)
    );

    private static final Map<String, CountryDefaults> LOOKUP = buildLookup();

    private CountryDefaultsRegistry() {
    }

    private static Map<String, CountryDefaults> buildLookup() {
        Map<String, CountryDefaults> map = new LinkedHashMap<>();
        for (CountryDefaults entry : ALL_COUNTRIES) {
            map.put(entry.isoCode().toUpperCase(Locale.ROOT), entry);
            map.put(entry.countryName().toUpperCase(Locale.ROOT), entry);
        }
        map.put("UAE", map.get("AE"));
        map.put("UK", map.get("GB"));
        map.put("USA", map.get("US"));
        map.put("UNITED STATES OF AMERICA", map.get("US"));
        map.put("OTHER", GLOBAL_FALLBACK);
        map.put("OTHERS", GLOBAL_FALLBACK);
        map.put("INTERNATIONAL", GLOBAL_FALLBACK);
        return Map.copyOf(map);
    }

    /**
     * Resolves country input (ISO-2 or full country name). Blank/null defaults to India for backwards compatibility.
     */
    public static CountryDefaults resolve(String countryInput) {
        if (countryInput == null || countryInput.isBlank()) {
            return INDIA;
        }
        String key = countryInput.trim().toUpperCase(Locale.ROOT);
        CountryDefaults matched = LOOKUP.get(key);
        if (matched != null) {
            return matched;
        }
        return GLOBAL_FALLBACK;
    }

    public static boolean isIndia(String countryInput) {
        return "IN".equalsIgnoreCase(resolve(countryInput).isoCode());
    }

    /**
     * Validates a browser-supplied IANA timezone if provided; otherwise returns the country's default timezone.
     */
    public static String resolveTimezone(String requestedTimezone, String countryInput) {
        if (requestedTimezone != null && !requestedTimezone.isBlank()) {
            String candidate = requestedTimezone.trim();
            if ("Asia/Calcutta".equalsIgnoreCase(candidate)) {
                return "Asia/Kolkata";
            }
            try {
                ZoneId.of(candidate);
                return candidate;
            } catch (Exception ignored) {
                // Fall back to canonical country default below
            }
        }
        return resolve(countryInput).defaultTimezone();
    }
}
