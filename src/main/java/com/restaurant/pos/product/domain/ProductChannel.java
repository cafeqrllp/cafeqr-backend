package com.restaurant.pos.product.domain;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

public enum ProductChannel {
    DELIVERY, QR_SCAN, TABLE, TAKEAWAY;

    /** Takeaway always sells every sellable product, so it can never be hidden per product. */
    public boolean isFilterable() {
        return this != TAKEAWAY;
    }

    public static Optional<ProductChannel> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String v = value.trim();
        for (ProductChannel c : values()) {
            if (c.name().equalsIgnoreCase(v)) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    public static Set<ProductChannel> parseList(String csv) {
        if (csv == null || csv.isBlank()) {
            return Collections.emptySet();
        }
        EnumSet<ProductChannel> result = EnumSet.noneOf(ProductChannel.class);
        for (String part : csv.split(",")) {
            parse(part).filter(ProductChannel::isFilterable).ifPresent(result::add);
        }
        return result;
    }

    /** Filterable channel names in enum order; null/blank/unknown values and TAKEAWAY are dropped. */
    public static List<String> namesOf(String csv) {
        return parseList(csv).stream().map(Enum::name).toList();
    }

    public static String toCsv(Collection<ProductChannel> channels) {
        if (channels == null) {
            return null;
        }
        String csv = channels.stream().filter(ProductChannel::isFilterable).sorted()
                .map(Enum::name).collect(Collectors.joining(","));
        return csv.isEmpty() ? null : csv;
    }

    public static ProductChannel fromFulfillmentType(String fulfillmentType) {
        if (fulfillmentType != null) {
            switch (fulfillmentType.trim().toUpperCase()) {
                case "DINE_IN": return TABLE;
                case "DELIVERY": return DELIVERY;
                default: break;
            }
        }
        return TAKEAWAY;
    }
}
