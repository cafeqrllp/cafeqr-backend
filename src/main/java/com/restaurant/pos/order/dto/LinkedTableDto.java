package com.restaurant.pos.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "A dining table currently occupied by an order (the primary table or a joined table)")
public class LinkedTableDto {

    @Schema(description = "Dining table UUID")
    private UUID id;

    @Schema(description = "Dining table number", example = "T4")
    private String tableNumber;

    @Schema(description = "True for the order's primary table, false for tables joined to it")
    private boolean primary;
}
