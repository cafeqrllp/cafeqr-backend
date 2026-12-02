package com.restaurant.pos.product.service;

import com.restaurant.pos.product.domain.ProductChannel;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Resolves the hidden-channel set of a product on write, reconciling the new
 * {@code hiddenChannels} field with the legacy {@code isDeliveryVisible} flag.
 */
final class ProductChannelPolicy {

    private ProductChannelPolicy() {
    }

    /**
     * @param current               channels currently hidden (empty for a new product)
     * @param requestedHidden       value of {@code hiddenChannels} in the request, null when absent
     * @param legacyDeliveryVisible value of the legacy {@code isDeliveryVisible} flag in the request
     */
    static Set<ProductChannel> resolve(Set<ProductChannel> current, List<String> requestedHidden,
            boolean legacyDeliveryVisible) {
        EnumSet<ProductChannel> result = EnumSet.noneOf(ProductChannel.class);
        if (requestedHidden != null) {
            for (String name : requestedHidden) {
                ProductChannel.parse(name).filter(ProductChannel::isFilterable).ifPresent(result::add);
            }
            return result;
        }
        if (current != null) {
            current.stream().filter(ProductChannel::isFilterable).forEach(result::add);
        }
        if (legacyDeliveryVisible) {
            result.remove(ProductChannel.DELIVERY);
        } else {
            result.add(ProductChannel.DELIVERY);
        }
        return result;
    }
}
