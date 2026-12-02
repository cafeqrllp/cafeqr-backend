package com.restaurant.pos.pos.sale.api;

import com.restaurant.pos.common.exception.GlobalExceptionHandler;
import com.restaurant.pos.pos.sale.dto.PosProductPageResponse;
import com.restaurant.pos.pos.sale.query.PosSaleQueryService;
import com.restaurant.pos.product.domain.ProductChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PosSaleQueryControllerChannelTest {

    private PosSaleQueryService queryService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        queryService = mock(PosSaleQueryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new PosSaleQueryController(queryService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        when(queryService.getProducts(any(), any(), anyInt(), any(), any()))
                .thenReturn(new PosProductPageResponse(List.of(), null, false));
    }

    @Test
    void invalidChannelReturns400() throws Exception {
        mockMvc.perform(get("/api/v1/pos/sale/products").param("channel", "BOGUS"))
                .andExpect(status().isBadRequest());

        verify(queryService, never()).getProducts(any(), any(), anyInt(), any(), any());
    }

    @Test
    void missingChannelDefaultsToTakeaway() throws Exception {
        mockMvc.perform(get("/api/v1/pos/sale/products"))
                .andExpect(status().isOk());

        verify(queryService).getProducts(isNull(), isNull(), eq(50), isNull(), eq(ProductChannel.TAKEAWAY));
    }

    @Test
    void explicitChannelIsPassedThrough() throws Exception {
        mockMvc.perform(get("/api/v1/pos/sale/products").param("channel", "table"))
                .andExpect(status().isOk());

        verify(queryService).getProducts(isNull(), isNull(), eq(50), isNull(), eq(ProductChannel.TABLE));
    }
}
