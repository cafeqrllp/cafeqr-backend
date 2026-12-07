package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderTable;
import com.restaurant.pos.order.dto.LinkedTableDto;
import com.restaurant.pos.order.dto.OrderDtoMapper;
import com.restaurant.pos.order.repository.OrderTableRepository;
import com.restaurant.pos.table.domain.RestaurantTable;
import com.restaurant.pos.table.repository.RestaurantTableRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Owns the order-to-table links (order_tables) for merged/joined tables and keeps the
 * linked tables' status in step with the order.
 */
@Service
@RequiredArgsConstructor
public class OrderTableService {

    private final OrderTableRepository orderTableRepository;
    private final RestaurantTableRepository tableRepository;

    @Transactional
    public void registerPrimary(Order order, RestaurantTable table) {
        orderTableRepository.save(newRow(order, table.getId(), true));
    }

    @Transactional
    public void replacePrimary(Order order, RestaurantTable newTable) {
        orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()).stream()
                .filter(OrderTable::isPrimary)
                .findFirst()
                .ifPresentOrElse(primary -> {
                    primary.setTableId(newTable.getId());
                    orderTableRepository.save(primary);
                }, () -> registerPrimary(order, newTable));
    }

    /** Moves the open table links from a voided revision to the order that replaces it. */
    @Transactional
    public void transferLinks(UUID fromOrderId, Order toOrder) {
        for (OrderTable row : orderTableRepository.findByOrderIdAndReleasedAtIsNull(fromOrderId)) {
            row.setOrderId(toOrder.getId());
            orderTableRepository.save(row);
        }
    }

    /**
     * Merge: the source order's open table links join the target order as non-primary tables.
     * The rows are re-pointed (not re-created), so no availability check runs and the
     * one-open-order-per-table index never sees two open rows for the same table.
     * Orders that set table_id without ever getting a row (QR dine-in, table-number-only orders)
     * get one here: the target's own table as its primary, and the source's table as a joined
     * table of the target. Otherwise the table reconcile would free a table that is still in use.
     */
    @Transactional
    public void transferTables(Order source, Order target) {
        List<OrderTable> targetRows = orderTableRepository.findByOrderIdAndReleasedAtIsNull(target.getId());
        if (target.getTableId() != null
                && targetRows.stream().noneMatch(OrderTable::isPrimary)
                && targetRows.stream().noneMatch(row -> target.getTableId().equals(row.getTableId()))) {
            claim(newRow(target, target.getTableId(), true), target.getTableNumber());
        }
        List<OrderTable> sourceRows = orderTableRepository.findByOrderIdAndReleasedAtIsNull(source.getId());
        for (OrderTable row : sourceRows) {
            row.setOrderId(target.getId());
            row.setPrimary(false);
            orderTableRepository.save(row);
        }
        if (source.getTableId() != null
                && !source.getTableId().equals(target.getTableId())
                && sourceRows.stream().noneMatch(row -> source.getTableId().equals(row.getTableId()))) {
            claim(newRow(target, source.getTableId(), false), source.getTableNumber());
        }
    }

    private void claim(OrderTable row, String tableNumber) {
        try {
            orderTableRepository.saveAndFlush(row);
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Table " + (tableNumber != null ? tableNumber : row.getTableId())
                    + " is currently linked to another order.");
        }
    }

    @Transactional
    public RestaurantTable linkTable(Order order, UUID tableId) {
        UUID clientId = TenantContext.getCurrentTenant();
        RestaurantTable table = tableRepository.findByIdAndClientIdAndOrgId(tableId, clientId, order.getOrgId())
                .orElseThrow(() -> new BusinessException("Table not found for this branch."));
        TableStatusRules.ensureTableAvailableForOrder(table);
        try {
            orderTableRepository.saveAndFlush(newRow(order, tableId, false));
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException("Table " + table.getTableNumber()
                    + " is currently linked to another order.");
        }
        table.setStatus("OCCUPIED");
        tableRepository.save(table);
        return table;
    }

    @Transactional
    public void unlinkTable(Order order, UUID tableId) {
        OrderTable link = orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()).stream()
                .filter(row -> tableId.equals(row.getTableId()))
                .findFirst()
                .orElseThrow(() -> new BusinessException("Table is not linked to this order."));
        if (link.isPrimary()) {
            throw new BusinessException("The primary table cannot be unlinked from the order.");
        }
        link.setReleasedAt(LocalDateTime.now());
        orderTableRepository.save(link);
        setTableStatus(tableId, order, "AVAILABLE");
    }

    @Transactional(readOnly = true)
    public List<UUID> linkedTableIds(UUID orderId) {
        return orderTableRepository.findByOrderIdAndReleasedAtIsNull(orderId).stream()
                .map(OrderTable::getTableId)
                .toList();
    }

    /**
     * Open table links for many orders in two queries (links, then table numbers), so list
     * endpoints do not issue a query per order. Per order: primary first, then link order.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<LinkedTableDto>> linkedTablesByOrderId(Collection<UUID> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return Map.of();
        }
        return toLinkedTables(orderTableRepository.findByOrderIdInAndReleasedAtIsNull(orderIds));
    }

    /** Per order: primary first, then link order. */
    private Map<UUID, List<LinkedTableDto>> toLinkedTables(List<OrderTable> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> numbers = new HashMap<>();
        tableRepository.findAllById(rows.stream().map(OrderTable::getTableId).collect(Collectors.toSet()))
                .forEach(table -> numbers.put(table.getId(), table.getTableNumber()));
        Comparator<OrderTable> linkOrder = Comparator
                .comparing((OrderTable row) -> !row.isPrimary())
                .thenComparing(OrderTable::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()));
        Map<UUID, List<LinkedTableDto>> byOrder = new HashMap<>();
        rows.stream().sorted(linkOrder).forEach(row -> byOrder
                .computeIfAbsent(row.getOrderId(), id -> new ArrayList<>())
                .add(LinkedTableDto.builder()
                        .id(row.getTableId())
                        .tableNumber(numbers.get(row.getTableId()))
                        .primary(row.isPrimary())
                        .build()));
        return byOrder;
    }

    /**
     * Table label ("T4 + T5") for each order's invoice. Uses the tables the bill was for: the open
     * links of a running order, or, once the order is closed and its links were released together,
     * the links released last (tables unlinked earlier in the order's life are left out). Orders
     * without links get their plain table number (null when they have no table).
     */
    @Transactional(readOnly = true)
    public Map<UUID, String> invoiceTableLabels(Collection<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return Map.of();
        }
        List<UUID> orderIds = orders.stream().map(Order::getId).filter(java.util.Objects::nonNull).distinct().toList();
        Map<UUID, List<LinkedTableDto>> billed = orderIds.isEmpty()
                ? Map.of()
                : toLinkedTables(billedRows(orderTableRepository.findByOrderIdIn(orderIds)));
        Map<UUID, String> labels = new HashMap<>();
        for (Order order : orders) {
            if (order.getId() != null) {
                labels.put(order.getId(),
                        OrderDtoMapper.buildTableLabel(order.getTableNumber(), billed.get(order.getId())));
            }
        }
        return labels;
    }

    private static List<OrderTable> billedRows(List<OrderTable> rows) {
        List<OrderTable> billed = new ArrayList<>();
        rows.stream().collect(Collectors.groupingBy(OrderTable::getOrderId)).values().forEach(orderRows -> {
            List<OrderTable> open = orderRows.stream().filter(row -> row.getReleasedAt() == null).toList();
            if (!open.isEmpty()) {
                billed.addAll(open);
                return;
            }
            LocalDateTime lastRelease = orderRows.stream().map(OrderTable::getReleasedAt)
                    .max(Comparator.naturalOrder()).orElse(null);
            orderRows.stream().filter(row -> row.getReleasedAt().equals(lastRelease)).forEach(billed::add);
        });
        return billed;
    }

    @Transactional
    public void releaseAll(Order order) {
        LocalDateTime now = LocalDateTime.now();
        for (OrderTable row : orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId())) {
            row.setReleasedAt(now);
            orderTableRepository.save(row);
            setTableStatus(row.getTableId(), order, "AVAILABLE");
        }
    }

    @Transactional
    public void occupyAll(Order order) {
        String status = "BILLED".equalsIgnoreCase(order.getOrderStatus()) ? "BILLED" : "OCCUPIED";
        for (OrderTable row : orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId())) {
            setTableStatus(row.getTableId(), order, status);
        }
    }

    private OrderTable newRow(Order order, UUID tableId, boolean primary) {
        return OrderTable.builder()
                .clientId(TenantContext.getCurrentTenant())
                .orgId(order.getOrgId())
                .orderId(order.getId())
                .tableId(tableId)
                .primary(primary)
                .build();
    }

    private void setTableStatus(UUID tableId, Order order, String status) {
        tableRepository.findByIdAndClientIdAndOrgId(tableId, TenantContext.getCurrentTenant(), order.getOrgId())
                .ifPresent(table -> {
                    table.setStatus(status);
                    tableRepository.save(table);
                });
    }
}
