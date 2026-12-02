package com.restaurant.pos.pos.sale.query;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.pos.sale.dto.PosProductPageDto;
import com.restaurant.pos.pos.sale.dto.ProductBean;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * POS product items carry their hidden channels so the cached POS catalog can be
 * filtered per channel on the client (online and offline).
 */
class PosProductHiddenChannelsMappingTest {

    /** Same defaults as the Spring Boot ObjectMapper used for HTTP responses and RedisCacheService. */
    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();

    private static PosProductSummaryView view(String hiddenChannelsCsv) {
        PosProductSummaryView v = mock(PosProductSummaryView.class);
        when(v.getId()).thenReturn(UUID.randomUUID());
        when(v.getName()).thenReturn("Tea");
        when(v.getHiddenChannels()).thenReturn(hiddenChannelsCsv);
        return v;
    }

    // ── PosProductSummaryDto (product page items) ──────────────────────────

    @Test
    void summaryDtoMapsCsvToNamesInEnumOrder() {
        assertThat(PosProductSummaryDto.from(view("QR_SCAN,DELIVERY")).getHiddenChannelList())
                .containsExactly("DELIVERY", "QR_SCAN");
    }

    @Test
    void summaryDtoMapsNullToEmptyList() {
        assertThat(PosProductSummaryDto.from(view(null)).getHiddenChannelList()).isEmpty();
    }

    @Test
    void summaryDtoDropsTakeaway() {
        assertThat(PosProductSummaryDto.from(view("TAKEAWAY,TABLE")).getHiddenChannelList())
                .containsExactly("TABLE");
    }

    @Test
    void summaryDtoIgnoresGarbage() {
        assertThat(PosProductSummaryDto.from(view(" , bogus,table ,,")).getHiddenChannelList())
                .containsExactly("TABLE");
        assertThat(PosProductSummaryDto.from(view("   ")).getHiddenChannelList()).isEmpty();
    }

    @Test
    void summaryDtoSerializesHiddenChannelsAsListAndAlwaysPresent() throws Exception {
        JsonNode hidden = mapper.valueToTree(PosProductSummaryDto.from(view("DELIVERY,QR_SCAN")));
        assertThat(hidden.get("hiddenChannels").isArray()).isTrue();
        assertThat(mapper.convertValue(hidden.get("hiddenChannels"), List.class))
                .containsExactly("DELIVERY", "QR_SCAN");
        assertThat(hidden.has("hiddenChannelList")).isFalse();

        JsonNode none = mapper.valueToTree(PosProductSummaryDto.from(view(null)));
        assertThat(none.get("hiddenChannels").isArray()).isTrue();
        assertThat(none.get("hiddenChannels")).isEmpty();
    }

    @Test
    void summaryDtoRoundTripsThroughCacheJson() throws Exception {
        PosProductPageDto page = new PosProductPageDto(
                List.of(PosProductSummaryDto.from(view("TABLE"))), null, false);
        PosProductPageDto back = mapper.readValue(mapper.writeValueAsString(page), PosProductPageDto.class);
        assertThat(back.getItems().get(0).getHiddenChannelList()).containsExactly("TABLE");
        assertThat(back.getItems().get(0).getHiddenChannels()).isEqualTo("TABLE");
    }

    @Test
    void oldCachedSummaryWithoutFieldStillDeserializes() throws Exception {
        String old = "{\"items\":[{\"id\":\"" + UUID.randomUUID() + "\",\"name\":\"Tea\"}],\"hasMore\":false}";
        PosProductPageDto back = mapper.readValue(old, PosProductPageDto.class);
        assertThat(back.getItems()).hasSize(1);
        assertThat(back.getItems().get(0).getName()).isEqualTo("Tea");
    }

    // ── ProductBean (sales-screen bootstrap list) ──────────────────────────

    @Test
    void productBeanMapsCsvToNamesInEnumOrder() {
        assertThat(ProductBean.from(view("QR_SCAN,DELIVERY"), true).getHiddenChannels())
                .containsExactly("DELIVERY", "QR_SCAN");
    }

    @Test
    void productBeanMapsNullToEmptyList() {
        assertThat(ProductBean.from(view(null), true).getHiddenChannels()).isEmpty();
    }

    @Test
    void productBeanDropsTakeaway() {
        assertThat(ProductBean.from(view("TAKEAWAY,TABLE"), true).getHiddenChannels())
                .containsExactly("TABLE");
    }

    @Test
    void productBeanIgnoresGarbage() {
        assertThat(ProductBean.from(view("nope,,DELIVERY;x"), true).getHiddenChannels()).isEmpty();
        assertThat(ProductBean.from(view("nope, delivery"), true).getHiddenChannels())
                .containsExactly("DELIVERY");
    }

    @Test
    void productBeanFromCachedSummaryDtoKeepsHiddenChannels() {
        PosProductSummaryDto cached = PosProductSummaryDto.from(view("DELIVERY,TABLE"));
        assertThat(ProductBean.from(cached, true).getHiddenChannels()).containsExactly("DELIVERY", "TABLE");
    }

    @Test
    void productBeanSerializesHiddenChannelsAlwaysPresent() {
        JsonNode none = mapper.valueToTree(ProductBean.from(view(null), true));
        assertThat(none.get("hiddenChannels").isArray()).isTrue();
        assertThat(none.get("hiddenChannels")).isEmpty();
    }

    @Test
    void oldCachedProductBeanWithoutFieldStillDeserializes() throws Exception {
        ProductBean back = mapper.readValue("{\"name\":\"Tea\"}", ProductBean.class);
        assertThat(back.getName()).isEqualTo("Tea");
    }
}
