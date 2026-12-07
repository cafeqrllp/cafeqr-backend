package com.restaurant.pos.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.UUID;

@Data
@Schema(description = "Request payload for merging another running order into this order (one bill)")
public class OrderMergeRequest {

    @NotNull(message = "Source order must not be null")
    @Schema(description = "UUID of the running order whose items move into this order; it is closed as MERGED",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID sourceOrderId;

    @Schema(description = "true: the source order's tables join this order; false: they are freed",
            defaultValue = "false")
    private boolean keepSourceTable;
}
