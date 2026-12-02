package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.domain.ProductChannel;
import com.restaurant.pos.product.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Rejects POS order lines whose product is hidden on the order's ordering channel.
 * <p>
 * Called only from the online POS create/update entry points (PosSaleCommandService,
 * OrderController). Never call it from OrderService or SyncService: offline-sync replays
 * describe sales that already happened and must not be rejected.
 * </p>
 * The channel is always derived server-side from the order's fulfillment type.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelAvailabilityGuard {

    private static final String COUNTER_TABLE = "COUNTER";

    private final ProductRepository productRepository;

    /**
     * Throws {@link BusinessException} for the first line whose product is not visible on
     * {@code channel}. Lines without a productId and products that cannot be found for the
     * current tenant are skipped (existence is validated elsewhere).
     */
    public void assertLinesAllowed(Collection<OrderLine> newLines, ProductChannel channel) {
        List<String> rejected = findHiddenLineNames(newLines, channel, true);
        if (!rejected.isEmpty()) {
            throw new BusinessException("Item not available for " + channel.name() + ": " + rejected.get(0));
        }
    }

    /**
     * Names (product name, else line name, else product id) of lines whose product is hidden on
     * {@code channel}. With {@code firstOnly} the scan stops at the first hit.
     */
    private List<String> findHiddenLineNames(Collection<OrderLine> newLines, ProductChannel channel, boolean firstOnly) {
        if (newLines == null || newLines.isEmpty() || channel == null) {
            return List.of();
        }
        List<UUID> productIds = newLines.stream()
                .filter(Objects::nonNull)
                .map(OrderLine::getProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (productIds.isEmpty()) {
            return List.of();
        }

        UUID tenantId = TenantContext.getCurrentTenant();
        Map<UUID, Product> products = productRepository.findByIdIn(productIds).stream()
                .filter(p -> p != null && p.getId() != null)
                .filter(p -> tenantId == null || p.getClientId() == null || tenantId.equals(p.getClientId()))
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));

        List<String> hidden = new ArrayList<>();
        for (OrderLine line : newLines) {
            if (line == null || line.getProductId() == null) {
                continue;
            }
            Product product = products.get(line.getProductId());
            if (product != null && !product.isVisibleOn(channel)) {
                String name = product.getName() != null ? product.getName()
                        : line.getProductName() != null ? line.getProductName() : String.valueOf(product.getId());
                hidden.add(name);
                if (firstOnly) {
                    break;
                }
            }
        }
        return hidden;
    }

    /**
     * Offline replays are never rejected; this only records, once per order, which lines the
     * online check would have rejected. Lookup failures are swallowed so logging can never
     * block a replay.
     */
    private void warnOfflineBypass(Order order) {
        try {
            ProductChannel channel = resolvePosChannel(order.getFulfillmentType(), order.getTableNumber());
            List<String> wouldReject = findHiddenLineNames(order.getLines(), channel, false);
            if (!wouldReject.isEmpty()) {
                String ref = order.getSourceLocalRef() != null ? order.getSourceLocalRef()
                        : order.getId() != null ? order.getId().toString() : "unknown";
                log.warn("Offline replay {} accepted with items hidden on {}: {}", ref, channel.name(),
                        String.join(", ", wouldReject));
            }
        } catch (RuntimeException e) {
            log.debug("Offline channel bypass check skipped: {}", e.getMessage());
        }
    }

    /**
     * Checks every line of a new online POS order. Non-sale orders (purchase, expense) and
     * offline replays are not checked.
     *
     * @param order       the mapped order entity (its fulfillmentType/tableNumber drive the channel)
     * @param orderSource the request's orderSource tag, if the client sent one
     */
    public void assertNewOrderAllowed(Order order, String orderSource) {
        if (order == null || !isSale(order.getOrderType())) {
            return;
        }
        if (isOfflineReplay(order.getSyncOrigin(), orderSource)) {
            warnOfflineBypass(order);
            return;
        }
        assertLinesAllowed(order.getLines(), resolvePosChannel(order.getFulfillmentType(), order.getTableNumber()));
    }

    /**
     * Checks only the lines an update adds: any line whose productId is not already on the
     * existing order. Lines already on the order are never blocked, so a live order whose
     * items were hidden later can still be edited and settled.
     */
    public void assertUpdateAllowed(Order existing, Order updates) {
        if (existing == null || updates == null || updates.getLines() == null || updates.getLines().isEmpty()) {
            return;
        }
        if (!isSale(existing.getOrderType())) {
            return;
        }
        Set<UUID> existingProductIds = existing.getLines() == null ? Set.of()
                : existing.getLines().stream()
                        .filter(Objects::nonNull)
                        .map(OrderLine::getProductId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());
        List<OrderLine> added = updates.getLines().stream()
                .filter(l -> l != null && l.getProductId() != null && !existingProductIds.contains(l.getProductId()))
                .toList();
        if (added.isEmpty()) {
            return;
        }
        String fulfillmentType = updates.getFulfillmentType() != null ? updates.getFulfillmentType() : existing.getFulfillmentType();
        String tableNumber = updates.getTableNumber() != null ? updates.getTableNumber() : existing.getTableNumber();
        assertLinesAllowed(added, resolvePosChannel(fulfillmentType, tableNumber));
    }

    /**
     * Maps a POS order to its ordering channel. The counter-sale pseudo-table "COUNTER" is
     * takeaway (unless it is a delivery), matching the counter-sale screen.
     */
    public static ProductChannel resolvePosChannel(String fulfillmentType, String tableNumber) {
        ProductChannel channel = ProductChannel.fromFulfillmentType(fulfillmentType);
        if (channel != ProductChannel.DELIVERY && tableNumber != null && COUNTER_TABLE.equalsIgnoreCase(tableNumber.trim())) {
            return ProductChannel.TAKEAWAY;
        }
        return channel;
    }

    static boolean isOfflineReplay(String syncOrigin, String orderSource) {
        boolean offlineOrigin = syncOrigin != null && syncOrigin.toUpperCase().contains("OFFLINE");
        boolean offlineSource = orderSource != null && "OFFLINE".equalsIgnoreCase(orderSource.trim());
        return offlineOrigin || offlineSource;
    }

    private static boolean isSale(OrderType type) {
        return type == null || type == OrderType.SALE;
    }
}
