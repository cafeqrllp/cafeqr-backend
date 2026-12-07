package com.restaurant.pos.order.repository;

import com.restaurant.pos.order.domain.OrderTable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderTableRepository extends JpaRepository<OrderTable, UUID> {
    List<OrderTable> findByOrderIdAndReleasedAtIsNull(UUID orderId);
    Optional<OrderTable> findByTableIdAndReleasedAtIsNull(UUID tableId);
    List<OrderTable> findByOrderIdInAndReleasedAtIsNull(Collection<UUID> orderIds);
    List<OrderTable> findByOrderIdIn(Collection<UUID> orderIds);
}
