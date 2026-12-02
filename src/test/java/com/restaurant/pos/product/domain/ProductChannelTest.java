package com.restaurant.pos.product.domain;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductChannelTest {

    @Test
    void parseList_ignoresUnknownsAndIsCaseInsensitive() {
        assertEquals(Set.of(ProductChannel.QR_SCAN, ProductChannel.DELIVERY),
                ProductChannel.parseList(" qr_scan , FOO,delivery"));
    }

    @Test
    void parseList_nullOrBlankIsEmpty() {
        assertTrue(ProductChannel.parseList(null).isEmpty());
        assertTrue(ProductChannel.parseList("").isEmpty());
    }

    @Test
    void toCsv_usesEnumOrderAndNullWhenEmpty() {
        assertEquals("DELIVERY,TABLE", ProductChannel.toCsv(Set.of(ProductChannel.TABLE, ProductChannel.DELIVERY)));
        assertNull(ProductChannel.toCsv(EnumSet.noneOf(ProductChannel.class)));
    }

    @Test
    void takeawayIsNotFilterable() {
        assertTrue(ProductChannel.DELIVERY.isFilterable());
        assertTrue(ProductChannel.QR_SCAN.isFilterable());
        assertTrue(ProductChannel.TABLE.isFilterable());
        assertEquals(false, ProductChannel.TAKEAWAY.isFilterable());
    }

    @Test
    void parseList_dropsTakeaway() {
        assertEquals(Set.of(ProductChannel.QR_SCAN), ProductChannel.parseList("TAKEAWAY,qr_scan"));
        assertTrue(ProductChannel.parseList("TAKEAWAY").isEmpty());
        assertEquals(ProductChannel.TAKEAWAY, ProductChannel.parse("takeaway").orElseThrow());
    }

    @Test
    void toCsv_dropsTakeaway() {
        assertEquals("QR_SCAN", ProductChannel.toCsv(Set.of(ProductChannel.TAKEAWAY, ProductChannel.QR_SCAN)));
        assertNull(ProductChannel.toCsv(Set.of(ProductChannel.TAKEAWAY)));
    }

    @Test
    void fromFulfillmentType_mapsKnownTypesAndDefaultsToTakeaway() {
        assertEquals(ProductChannel.TABLE, ProductChannel.fromFulfillmentType("DINE_IN"));
        assertEquals(ProductChannel.TAKEAWAY, ProductChannel.fromFulfillmentType("TAKEAWAY"));
        assertEquals(ProductChannel.DELIVERY, ProductChannel.fromFulfillmentType("DELIVERY"));
        assertEquals(ProductChannel.TAKEAWAY, ProductChannel.fromFulfillmentType(null));
        assertEquals(ProductChannel.TAKEAWAY, ProductChannel.fromFulfillmentType("junk"));
    }
}
