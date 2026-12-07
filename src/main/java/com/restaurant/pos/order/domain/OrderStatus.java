package com.restaurant.pos.order.domain;

public enum OrderStatus {
    DRAFT,
    CONFIRMED,
    IN_PROGRESS,
    READY,
    BILLED,
    COMPLETED,
    CANCELLED,
    VOID,
    MERGED
}
