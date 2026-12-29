package com.restaurant.pos.hardwareorder.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateHardwareOrderRequest {
    private String planId; // "STARTER", "PRO", "SOFTWARE_ONLY"
    private String currency; // Optional: "INR" or "USD" (validated server-side)
    private List<String> selectedModules; // Optional add-on ModuleName values
    private CustomerDetailsDto customer;
}
