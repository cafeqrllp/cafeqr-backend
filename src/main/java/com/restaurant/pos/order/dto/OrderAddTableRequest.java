package com.restaurant.pos.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.UUID;

@Data
@Schema(description = "Request payload for joining an additional dining table to an order")
public class OrderAddTableRequest {

    @NotNull(message = "Table must not be null")
    @Schema(description = "Unique UUID of the dining table to join to the order", requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID tableId;
}
