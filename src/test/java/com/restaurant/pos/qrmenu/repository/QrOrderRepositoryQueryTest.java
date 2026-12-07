package com.restaurant.pos.qrmenu.repository;

import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QrOrderRepositoryQueryTest {

    @Test
    void findActiveOrdersByTable_excludesMergedOrders() throws Exception {
        // A guest scanning a table must never append items to an order that was merged into another
        // order: nobody bills the MERGED order, so those items would never be paid for.
        String jpql = QrOrderRepository.class
                .getMethod("findActiveOrdersByTable", UUID.class, UUID.class, UUID.class, String.class,
                        LocalDateTime.class)
                .getAnnotation(Query.class)
                .value();

        String exclusion = jpql.substring(jpql.indexOf("NOT IN"), jpql.indexOf(')', jpql.indexOf("NOT IN")) + 1);
        assertThat(exclusion).contains("'MERGED'", "'COMPLETED'", "'CANCELLED'", "'VOID'", "'PAID'");
    }
}
