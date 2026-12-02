package com.restaurant.pos.product.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ProductJsonTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void deserializesHiddenChannelsIntoRequestedList() throws Exception {
        Product p = mapper.readValue("{\"name\":\"x\",\"hiddenChannels\":[\"QR_SCAN\"]}", Product.class);
        assertEquals(List.of("QR_SCAN"), p.getRequestedHiddenChannels());
        assertTrue(p.getHiddenChannelSet().isEmpty());
    }

    @Test
    void absentHiddenChannelsLeavesRequestedNull() throws Exception {
        Product p = mapper.readValue("{\"name\":\"x\"}", Product.class);
        assertNull(p.getRequestedHiddenChannels());
    }

    @Test
    void serializationDoesNotLeakRawCsv() throws Exception {
        Product p = new Product();
        p.setHiddenChannelSet(Set.of(ProductChannel.QR_SCAN));
        JsonNode n = mapper.valueToTree(p);
        JsonNode hc = n.get("hiddenChannels");
        assertFalse(hc != null && hc.isTextual(), "raw CSV leaked: " + hc);
        assertFalse(n.toString().contains("QR_SCAN"));
    }
}
