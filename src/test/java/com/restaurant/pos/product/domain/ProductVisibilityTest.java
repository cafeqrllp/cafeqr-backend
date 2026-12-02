package com.restaurant.pos.product.domain;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductVisibilityTest {

    @Test
    void newProductIsVisibleOnAllChannels() {
        Product p = new Product();
        for (ProductChannel c : ProductChannel.values()) {
            assertTrue(p.isVisibleOn(c));
        }
    }

    @Test
    void hiddenChannelOnlyAffectsThatChannel() {
        Product p = new Product();
        p.setHiddenChannelSet(Set.of(ProductChannel.QR_SCAN));
        assertFalse(p.isVisibleOn(ProductChannel.QR_SCAN));
        assertTrue(p.isVisibleOn(ProductChannel.DELIVERY));
        assertTrue(p.isVisibleOn(ProductChannel.TABLE));
        assertTrue(p.isVisibleOn(ProductChannel.TAKEAWAY));
    }

    @Test
    void takeawayIsVisibleEvenWhenEveryOtherChannelIsHidden() {
        Product p = new Product();
        p.setHiddenChannelSet(Set.of(ProductChannel.DELIVERY, ProductChannel.QR_SCAN, ProductChannel.TABLE));
        assertTrue(p.isVisibleOn(ProductChannel.TAKEAWAY));
        assertFalse(p.isVisibleOn(ProductChannel.TABLE));
    }

    @Test
    void hidingTakeawayIsDroppedOnWriteAndIgnoredOnRead() {
        Product p = new Product();
        p.setHiddenChannelSet(Set.of(ProductChannel.TAKEAWAY, ProductChannel.QR_SCAN));
        assertEquals(Set.of(ProductChannel.QR_SCAN), p.getHiddenChannelSet());
        assertTrue(p.isVisibleOn(ProductChannel.TAKEAWAY));

        Product stray = new Product();
        stray.setHiddenChannels("TAKEAWAY");
        assertTrue(stray.getHiddenChannelSet().isEmpty());
        assertTrue(stray.isVisibleOn(ProductChannel.TAKEAWAY));
    }

    @Test
    void ingredientIsNotVisibleOnTakeaway() {
        Product p = new Product();
        p.setIngredient(true);
        assertFalse(p.isVisibleOn(ProductChannel.TAKEAWAY));
    }

    @Test
    void ingredientFlagHidesEverywhereWithoutLosingStoredList() {
        Product p = new Product();
        p.setHiddenChannelSet(Set.of(ProductChannel.QR_SCAN));
        p.setIngredient(true);
        for (ProductChannel c : ProductChannel.values()) {
            assertFalse(p.isVisibleOn(c));
        }
        p.setIngredient(false);
        assertFalse(p.isVisibleOn(ProductChannel.QR_SCAN));
        assertTrue(p.isVisibleOn(ProductChannel.TABLE));
    }

    @Test
    void ingredientProductTypeHidesEverywhere() {
        Product p = new Product();
        p.setProductType(" ingredient ");
        for (ProductChannel c : ProductChannel.values()) {
            assertFalse(p.isVisibleOn(c));
        }
    }
}
