package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.table.domain.RestaurantTable;

/** Table status helpers shared by OrderService and OrderTableService. */
final class TableStatusRules {

    private TableStatusRules() {
    }

    static void ensureTableAvailableForOrder(RestaurantTable table) {
        String status = normalizeTableStatus(table.getStatus());
        if (!"AVAILABLE".equals(status)) {
            throw new BusinessException(
                    "Table " + table.getTableNumber()
                            + " is currently " + tableStatusLabel(status)
                            + ". Change it to Available before placing an order.");
        }
    }

    static String normalizeTableStatus(String status) {
        if (status == null || status.isBlank()) {
            return "AVAILABLE";
        }
        return status.trim().toUpperCase();
    }

    static String tableStatusLabel(String status) {
        return "MAINTENANCE".equalsIgnoreCase(status) ? "HOLD" : status;
    }
}
