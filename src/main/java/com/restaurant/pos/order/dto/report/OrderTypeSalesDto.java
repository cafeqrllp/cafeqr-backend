package com.restaurant.pos.order.dto.report;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** One row of the order-type-wise sales history: sales for one fulfillment type on one business day. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderTypeSalesDto {
    /** Business-day (branch timezone), ISO yyyy-MM-dd. */
    private String date;
    /** DINE_IN, TAKEAWAY, DELIVERY (or another stored fulfillment type). */
    private String orderType;
    private long orderCount;
    private BigDecimal totalAmount;
}
