package com.restaurant.pos.order.controller;

import com.restaurant.pos.common.dto.ApiResponse;
import com.restaurant.pos.order.dto.report.PaymentRevisionDto;
import com.restaurant.pos.order.service.PaymentRevisionService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentRevisionController {

    private final PaymentRevisionService paymentRevisionService;

    @GetMapping("/{id}/revisions")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'ADMIN', 'MANAGER', 'STAFF')")
    @Operation(summary = "Get payment revision history",
            description = "Returns every version of a payment (voided predecessors + current), oldest first.")
    public ResponseEntity<ApiResponse<List<PaymentRevisionDto>>> getPaymentRevisions(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(paymentRevisionService.getRevisions(id)));
    }
}
