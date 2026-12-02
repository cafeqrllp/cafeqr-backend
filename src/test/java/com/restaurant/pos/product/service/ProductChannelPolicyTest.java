package com.restaurant.pos.product.service;

import com.restaurant.pos.product.domain.ProductChannel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.restaurant.pos.product.domain.ProductChannel.DELIVERY;
import static com.restaurant.pos.product.domain.ProductChannel.QR_SCAN;
import static org.assertj.core.api.Assertions.assertThat;

class ProductChannelPolicyTest {

    @Test
    void requestedHiddenChannelsWinOverLegacyFlag() {
        Set<ProductChannel> result = ProductChannelPolicy.resolve(Set.of(DELIVERY), List.of("QR_SCAN"), true);
        assertThat(result).containsExactly(QR_SCAN);
    }

    @Test
    void legacyFalseAddsDelivery() {
        Set<ProductChannel> result = ProductChannelPolicy.resolve(Set.of(QR_SCAN), null, false);
        assertThat(result).containsExactlyInAnyOrder(QR_SCAN, DELIVERY);
    }

    @Test
    void legacyTrueRemovesDelivery() {
        Set<ProductChannel> result = ProductChannelPolicy.resolve(Set.of(QR_SCAN, DELIVERY), null, true);
        assertThat(result).containsExactly(QR_SCAN);
    }

    @Test
    void legacyTrueLeavesOtherChannelsAlone() {
        Set<ProductChannel> result = ProductChannelPolicy.resolve(Set.of(QR_SCAN), null, true);
        assertThat(result).containsExactly(QR_SCAN);
    }

    @Test
    void requestedTakeawayIsDropped() {
        Set<ProductChannel> result = ProductChannelPolicy.resolve(Set.of(), List.of("TAKEAWAY", "QR_SCAN"), true);
        assertThat(result).containsExactly(QR_SCAN);
    }

    @Test
    void strayCurrentTakeawayIsDroppedOnLegacyPath() {
        Set<ProductChannel> result = ProductChannelPolicy.resolve(Set.of(ProductChannel.TAKEAWAY, QR_SCAN), null, true);
        assertThat(result).containsExactly(QR_SCAN);
    }

    @Test
    void emptyRequestedListClearsAll() {
        Set<ProductChannel> result = ProductChannelPolicy.resolve(Set.of(QR_SCAN, DELIVERY), List.of(), false);
        assertThat(result).isEmpty();
    }
}
