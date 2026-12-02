package com.restaurant.pos.order.dto.report;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One version of a payment in its revision history (oldest = Rev 1). Voided versions were replaced
 * by a later edit; the version with {@code current = true} is the live one.
 */
@Data
@Builder
public class PaymentRevisionDto {
    private UUID id;
    private int revisionNumber;
    /** Reference number without any internal "_VOID_n" suffix. */
    private String referenceNo;
    private String paymentMethod;
    private BigDecimal amount;
    /** UTC wall-clock time, same convention as the payments table. */
    private LocalDateTime paymentDate;
    /** ACTIVE or VOID. */
    private String status;
    private boolean current;
    private String description;
    private String createdBy;
    private String updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
