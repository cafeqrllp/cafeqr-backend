package com.restaurant.pos.purchase.query;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.exception.ResourceNotFoundException;
import com.restaurant.pos.common.service.CurrencyScaleService;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.dto.OrderResponseDto;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.purchase.dto.PurchaseOrderSummaryDto;
import com.restaurant.pos.purchase.mapper.PurchaseOrderDtoMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * CQRS Query Service for Purchase Orders.
 * searchPurchaseOrders() returns lightweight PurchaseOrderSummaryDto (no lines, no N+1 user/invoice queries).
 * getPurchaseOrder(id) returns the full OrderResponseDto with lines and all detail for the popup.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseOrderQueryService {

    private final OrderRepository orderRepository;
    private final PurchaseOrderDtoMapper purchaseOrderDtoMapper;
    private final com.restaurant.pos.order.service.OrderService orderService;
    private final com.restaurant.pos.purchasing.repository.VendorRepository vendorRepository;
    private final CurrencyScaleService currencyScale;
    private final com.restaurant.pos.product.repository.ProductRepository productRepository;
    private final com.restaurant.pos.client.repository.OrganizationRepository organizationRepository;
    private final com.restaurant.pos.client.repository.ClientRepository clientRepository;
    private final com.restaurant.pos.order.repository.PaymentRepository paymentRepository;
    private final com.restaurant.pos.order.repository.PaymentSplitRepository paymentSplitRepository;

    /**
     * Paginated purchase order history list mapped to lightweight PurchaseOrderSummaryDto.
     * Uses composite indexes and Specification filters to fetch orders cleanly.
     * Line items and lazy sub-queries are skipped for history listing.
     */
    @Transactional(readOnly = true)
    public Page<PurchaseOrderSummaryDto> searchPurchaseOrders(PurchaseOrderSearchRequest request, Pageable pageable) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = resolveOrgId(request.getBranchId());

        Specification<Order> spec = PurchaseOrderSpecifications.withFilters(request, clientId, orgId);
        Page<Order> pageResult = orderRepository.findAll(spec, pageable);
        List<UUID> orderIds = pageResult.getContent().stream().map(Order::getId).toList();
        Map<UUID, Integer> itemCounts = new HashMap<>();
        if (!orderIds.isEmpty()) {
            for (Object[] row : orderRepository.countLinesByOrderIds(orderIds)) {
                itemCounts.put((UUID) row[0], ((Number) row[1]).intValue());
            }
        }
        // One batched lookup for supplier names (avoids N+1) so the list can show/search by vendor.
        Map<UUID, String> vendorNames = new HashMap<>();
        java.util.Set<UUID> vendorIds = pageResult.getContent().stream()
                .map(Order::getVendorId).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        if (!vendorIds.isEmpty()) {
            vendorRepository.findAllById(vendorIds).forEach(v -> {
                if (clientId == null || clientId.equals(v.getClientId())) vendorNames.put(v.getId(), v.getName());
            });
        }
        return pageResult.map(order -> {
            PurchaseOrderSummaryDto dto = purchaseOrderDtoMapper.toSummaryDto(order);
            dto.setItemCount(itemCounts.getOrDefault(order.getId(), 0));
            dto.setVendorName(vendorNames.get(order.getVendorId()));
            return dto;
        });
    }

    @Transactional(readOnly = true)
    public List<OrderResponseDto> getDraftPurchaseOrders() {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = resolveOrgId(null);

        List<Order> drafts = (orgId != null)
                ? orderRepository.findByClientIdAndOrgIdAndOrderTypeOrderByCreatedAtDesc(clientId, orgId, OrderType.PURCHASE)
                : orderRepository.findByClientIdAndOrderTypeOrderByCreatedAtDesc(clientId, OrderType.PURCHASE);

        return drafts.stream()
                .filter(o -> "DRAFT".equalsIgnoreCase(o.getOrderStatus()))
                .map(purchaseOrderDtoMapper::toResponseDto)
                .toList();
    }

    /**
     * Returns the FULL purchase order DTO with line items, user names, and linked invoice/payment refs.
     * Called when the user opens a specific order in the detail popup.
     */
    @Transactional(readOnly = true)
    public OrderResponseDto getPurchaseOrder(UUID orderId) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = resolveOrgId(null);

        Order order = orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase Order not found for ID: " + orderId));

        if (order.getOrderType() != null && order.getOrderType() != OrderType.PURCHASE) {
            throw new BusinessException("Order " + orderId + " is not a Purchase Order");
        }

        return purchaseOrderDtoMapper.toResponseDto(order);
    }

    /**
     * Returns revision history for a purchase order (current + VOID predecessors).
     */
    @Transactional(readOnly = true)
    public List<OrderResponseDto> getPurchaseOrderRevisions(UUID orderId) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = resolveOrgId(null);
        Order current = orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase Order not found for ID: " + orderId));

        String baseOrderNo = current.getOrderNo();
        if (baseOrderNo != null && baseOrderNo.contains("_VOID_")) {
            baseOrderNo = baseOrderNo.substring(0, baseOrderNo.indexOf("_VOID_"));
        }
        String voidPrefix = baseOrderNo + "_VOID_%";

        return orderRepository.findAllRevisionsByOrderNoAndOrgId(clientId, orgId, baseOrderNo, voidPrefix)
                .stream()
                .map(purchaseOrderDtoMapper::toResponseDto)
                .toList();
    }

    /**
     * Returns payment splits for a settled mixed payment purchase order.
     */
    @Transactional(readOnly = true)
    public List<com.restaurant.pos.order.dto.PaymentSplitResponseDto> getPaymentSplits(UUID orderId) {
        // What was actually paid, never a guessed split. (OrderService.getPaymentSplits invents a
        // 50/50 Cash/Online split for MIXED payments without split rows.)
        List<com.restaurant.pos.order.domain.Payment> active = paymentRepository.findByOrderId(orderId).stream()
                .filter(this::isActivePayment)
                .toList();

        // Current layout: one payment per method, like Sales.
        List<com.restaurant.pos.order.dto.PaymentSplitResponseDto> perMethod = active.stream()
                .filter(p -> !"MIXED".equalsIgnoreCase(p.getPaymentMethod()))
                .map(p -> new com.restaurant.pos.order.dto.PaymentSplitResponseDto(
                        p.getId(), p.getPaymentMethod(), p.getAmountPaid(), p.getReferenceNo()))
                .toList();
        if (!perMethod.isEmpty()) {
            return perMethod;
        }

        // Older layout: a single MIXED payment with split rows underneath.
        return active.stream()
                .filter(p -> "MIXED".equalsIgnoreCase(p.getPaymentMethod()))
                .findFirst()
                .map(p -> paymentSplitRepository.findByPaymentIdOrderByCreatedAtAsc(p.getId()).stream()
                        .map(ps -> new com.restaurant.pos.order.dto.PaymentSplitResponseDto(
                                ps.getId(), ps.getPaymentMethod(), ps.getAmount(), ps.getReferenceNo()))
                        .toList())
                .orElse(List.of());
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Purchase Reporting Methods
    // ─────────────────────────────────────────────────────────────────────────

    private List<Order> fetchFilteredPurchaseOrders(java.time.Instant from, java.time.Instant to, UUID orgId, UUID vendorId, UUID warehouseId, boolean fetchLines) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveOrgId(orgId);

        return orderRepository.findAll((root, query, cb) -> {
            var predicates = new java.util.ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("clientId"), clientId));
            if (resolvedOrgId != null) {
                predicates.add(cb.equal(root.get("orgId"), resolvedOrgId));
            }
            if (vendorId != null) {
                predicates.add(cb.equal(root.get("vendorId"), vendorId));
            }
            if (warehouseId != null) {
                predicates.add(cb.equal(root.get("warehouseId"), warehouseId));
            }
            predicates.add(cb.equal(root.get("orderType"), OrderType.PURCHASE));
            predicates.add(cb.equal(root.get("isactive"), "Y"));
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("orderDate"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("orderDate"), to));
            }
            if (fetchLines && Long.class != query.getResultType() && long.class != query.getResultType()) {
                root.fetch("lines", jakarta.persistence.criteria.JoinType.LEFT);
                query.distinct(true);
            }
            query.orderBy(cb.desc(root.get("orderDate")));
            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        });
    }

    private int currencyDp(UUID orgId) {
        UUID resolvedOrgId = resolveOrgId(orgId);
        return currencyScale.decimalPlaces(TenantContext.getCurrentTenant(), resolvedOrgId);
    }

    private UUID resolveOrgId(UUID requestedOrgId) {
        UUID selectedOrgId = TenantContext.getCurrentOrg();
        if (selectedOrgId != null) {
            if (requestedOrgId != null && !selectedOrgId.equals(requestedOrgId)) {
                throw new BusinessException("The requested branch does not match the active branch.");
            }
            return selectedOrgId;
        }
        if (com.restaurant.pos.common.util.SecurityUtils.isSuperAdmin()) {
            throw new BusinessException("Select a branch before viewing purchase orders.");
        }
        return null;
    }

    private java.math.BigDecimal safe(java.math.BigDecimal val) {
        return val != null ? val : java.math.BigDecimal.ZERO;
    }

    @Transactional(readOnly = true)
    public com.restaurant.pos.purchase.dto.PurchaseReportSummaryDto getPurchaseSummary(
            java.time.Instant from, java.time.Instant to, UUID orgId, UUID vendorId, UUID warehouseId) {
        List<Order> orders = fetchFilteredPurchaseOrders(from, to, orgId, vendorId, warehouseId, false);

        int dp = currencyDp(orgId);
        java.math.BigDecimal totalPurchases = java.math.BigDecimal.ZERO;
        java.math.BigDecimal totalPaid = java.math.BigDecimal.ZERO;
        java.math.BigDecimal totalUnpaid = java.math.BigDecimal.ZERO;
        java.math.BigDecimal totalTax = java.math.BigDecimal.ZERO;
        java.math.BigDecimal totalDiscount = java.math.BigDecimal.ZERO;
        long totalOrders = 0;
        long receivedOrders = 0;
        long draftOrders = 0;
        long valuedOrders = 0; // orders counted in totalPurchases (not void/cancelled)

        java.util.Map<String, Long> statusCounts = new java.util.HashMap<>();
        java.util.Map<String, Long> paymentStatusCounts = new java.util.HashMap<>();

        for (Order o : orders) {
            String status = o.getOrderStatus() != null ? o.getOrderStatus().toUpperCase() : "UNKNOWN";
            String payStatus = com.restaurant.pos.purchase.domain.PurchasePaymentStatus.effective(o.getOrderStatus(), o.getPaymentStatus());

            totalOrders++;
            statusCounts.merge(status, 1L, Long::sum);
            paymentStatusCounts.merge(payStatus, 1L, Long::sum);

            if ("DRAFT".equals(status)) {
                draftOrders++;
            }
            if ("COMPLETED".equals(status) || Boolean.TRUE.equals(o.getIsReceived())) {
                receivedOrders++;
            }

            if (!"VOID".equals(status) && !"CANCELLED".equals(status)) {
                valuedOrders++;
                java.math.BigDecimal grandTotal = safe(o.getGrandTotal());
                totalPurchases = totalPurchases.add(grandTotal);
                totalTax = totalTax.add(safe(o.getTotalTaxAmount()));
                totalDiscount = totalDiscount.add(safe(o.getTotalDiscountAmount()));

                if ("PAID".equals(payStatus)) {
                    totalPaid = totalPaid.add(grandTotal);
                } else if ("PARTIAL".equals(payStatus)) {
                    java.math.BigDecimal half = grandTotal.divide(java.math.BigDecimal.valueOf(2), dp, java.math.RoundingMode.HALF_UP);
                    totalPaid = totalPaid.add(half);
                    totalUnpaid = totalUnpaid.add(grandTotal.subtract(half));
                } else {
                    totalUnpaid = totalUnpaid.add(grandTotal);
                }
            }
        }

        // Average over the same orders totalPurchases sums, so cancelled orders do not drag it down.
        long nonDraftCount = valuedOrders;
        java.math.BigDecimal averageOrderValue = (nonDraftCount > 0 && totalPurchases.compareTo(java.math.BigDecimal.ZERO) > 0)
                ? totalPurchases.divide(java.math.BigDecimal.valueOf(nonDraftCount), dp, java.math.RoundingMode.HALF_UP)
                : java.math.BigDecimal.ZERO;

        return com.restaurant.pos.purchase.dto.PurchaseReportSummaryDto.builder()
                .totalPurchases(totalPurchases)
                .totalPaid(totalPaid)
                .totalUnpaid(totalUnpaid)
                .totalTax(totalTax)
                .totalDiscount(totalDiscount)
                .totalOrders(totalOrders)
                .receivedOrders(receivedOrders)
                .draftOrders(draftOrders)
                .averageOrderValue(averageOrderValue)
                .statusCounts(statusCounts)
                .paymentStatusCounts(paymentStatusCounts)
                .build();
    }

    @Transactional(readOnly = true)
    public List<com.restaurant.pos.purchase.dto.PurchaseItemReportDto> getPurchaseItemReport(
            java.time.Instant from, java.time.Instant to, UUID orgId, UUID vendorId, UUID warehouseId) {
        List<Order> orders = fetchFilteredPurchaseOrders(from, to, orgId, vendorId, warehouseId, true);

        class ItemAccumulator {
            String productName;
            String categoryName;
            String uom;
            Integer uomPrecision;
            java.math.BigDecimal totalQuantity = java.math.BigDecimal.ZERO;
            java.math.BigDecimal totalSpent = java.math.BigDecimal.ZERO;
            long orderCount = 0;
        }

        java.util.Map<String, ItemAccumulator> itemMap = new java.util.LinkedHashMap<>();

        // Purchase lines don't store category_name, so resolve it from the product in one batch.
        java.util.Set<UUID> productIds = orders.stream()
                .filter(o -> o.getLines() != null)
                .flatMap(o -> o.getLines().stream())
                .map(com.restaurant.pos.order.domain.OrderLine::getProductId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Map<UUID, String> productCategories = new HashMap<>();
        if (!productIds.isEmpty()) {
            productRepository.findAllById(productIds).forEach(p -> {
                if (p.getCategory() != null && p.getCategory().getName() != null) {
                    productCategories.put(p.getId(), p.getCategory().getName());
                }
            });
        }

        for (Order o : orders) {
            String status = o.getOrderStatus() != null ? o.getOrderStatus().toUpperCase() : "";
            if ("VOID".equals(status) || "CANCELLED".equals(status)) {
                continue;
            }
            if (o.getLines() == null) continue;

            java.util.Set<String> itemsSeenInOrder = new java.util.HashSet<>();
            for (com.restaurant.pos.order.domain.OrderLine line : o.getLines()) {
                if (!line.isActive()) continue;
                String pName = line.getProductName() != null ? line.getProductName() : "Unknown Item";
                String cat = line.getCategoryName() != null && !line.getCategoryName().isBlank()
                        ? line.getCategoryName()
                        : productCategories.getOrDefault(line.getProductId(), "General");
                String uom = line.getUnitOfMeasure() != null ? line.getUnitOfMeasure() : "pcs";
                String key = pName + "|||" + cat + "|||" + uom;

                ItemAccumulator acc = itemMap.computeIfAbsent(key, k -> {
                    ItemAccumulator a = new ItemAccumulator();
                    a.productName = pName;
                    a.categoryName = cat;
                    a.uom = uom;
                    a.uomPrecision = line.getUomPrecision();
                    return a;
                });

                acc.totalQuantity = acc.totalQuantity.add(safe(line.getQuantity()));
                acc.totalSpent = acc.totalSpent.add(safe(line.getLineTotal()));

                if (itemsSeenInOrder.add(key)) {
                    acc.orderCount++;
                }
            }
        }

        return itemMap.values().stream()
                .map(acc -> {
                    java.math.BigDecimal avgCost = acc.totalQuantity.compareTo(java.math.BigDecimal.ZERO) > 0
                            ? acc.totalSpent.divide(acc.totalQuantity, 2, java.math.RoundingMode.HALF_UP)
                            : java.math.BigDecimal.ZERO;

                    return com.restaurant.pos.purchase.dto.PurchaseItemReportDto.builder()
                            .productName(acc.productName)
                            .categoryName(acc.categoryName)
                            .uom(acc.uom)
                            .uomPrecision(acc.uomPrecision)
                            .totalQuantity(acc.totalQuantity)
                            .totalSpent(acc.totalSpent)
                            .avgUnitCost(avgCost)
                            .orderCount(acc.orderCount)
                            .build();
                })
                .sorted((a, b) -> b.getTotalSpent().compareTo(a.getTotalSpent()))
                .collect(java.util.stream.Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<com.restaurant.pos.purchase.dto.PurchaseVendorReportDto> getPurchaseVendorReport(
            java.time.Instant from, java.time.Instant to, UUID orgId, UUID vendorId, UUID warehouseId) {
        List<Order> orders = fetchFilteredPurchaseOrders(from, to, orgId, vendorId, warehouseId, false);

        UUID clientId = TenantContext.getCurrentTenant();
        int dp = currencyDp(orgId);
        java.util.Map<UUID, String> vendorNameCache = new java.util.HashMap<>();
        try {
            vendorRepository.findByClientIdOrderByNameAsc(clientId).forEach(v -> {
                if (v.getId() != null) vendorNameCache.put(v.getId(), v.getName());
            });
        } catch (Exception ignored) {}

        class VendorAccumulator {
            UUID vendorId;
            String vendorName;
            long orderCount = 0;
            java.math.BigDecimal totalBilled = java.math.BigDecimal.ZERO;
            java.math.BigDecimal totalPaid = java.math.BigDecimal.ZERO;
            java.math.BigDecimal outstandingBalance = java.math.BigDecimal.ZERO;
            java.time.Instant lastOrderDate = null;
        }

        java.util.Map<UUID, VendorAccumulator> vendorMap = new java.util.LinkedHashMap<>();

        for (Order o : orders) {
            String status = o.getOrderStatus() != null ? o.getOrderStatus().toUpperCase() : "";
            if ("VOID".equals(status) || "CANCELLED".equals(status)) {
                continue;
            }

            UUID vId = o.getVendorId();
            if (vId == null) continue;

            VendorAccumulator acc = vendorMap.computeIfAbsent(vId, k -> {
                VendorAccumulator va = new VendorAccumulator();
                va.vendorId = vId;
                va.vendorName = vendorNameCache.getOrDefault(vId, "Vendor " + vId.toString().substring(0, 8));
                return va;
            });

            acc.orderCount++;
            java.math.BigDecimal grandTotal = safe(o.getGrandTotal());
            acc.totalBilled = acc.totalBilled.add(grandTotal);

            String payStatus = com.restaurant.pos.purchase.domain.PurchasePaymentStatus.effective(o.getOrderStatus(), o.getPaymentStatus());
            if ("PAID".equals(payStatus)) {
                acc.totalPaid = acc.totalPaid.add(grandTotal);
            } else if ("PARTIAL".equals(payStatus)) {
                java.math.BigDecimal half = grandTotal.divide(java.math.BigDecimal.valueOf(2), dp, java.math.RoundingMode.HALF_UP);
                acc.totalPaid = acc.totalPaid.add(half);
                acc.outstandingBalance = acc.outstandingBalance.add(grandTotal.subtract(half));
            } else {
                acc.outstandingBalance = acc.outstandingBalance.add(grandTotal);
            }

            java.time.Instant dt = o.getOrderDate() != null
                    ? o.getOrderDate()
                    : (o.getCreatedAt() != null ? o.getCreatedAt().toInstant(java.time.ZoneOffset.UTC) : null);
            if (dt != null && (acc.lastOrderDate == null || dt.isAfter(acc.lastOrderDate))) {
                acc.lastOrderDate = dt;
            }
        }

        return vendorMap.values().stream()
                .map(va -> com.restaurant.pos.purchase.dto.PurchaseVendorReportDto.builder()
                        .vendorId(va.vendorId)
                        .vendorName(va.vendorName)
                        .orderCount(va.orderCount)
                        .totalBilled(va.totalBilled)
                        .totalPaid(va.totalPaid)
                        .outstandingBalance(va.outstandingBalance)
                        .lastOrderDate(va.lastOrderDate)
                        .build())
                .sorted((a, b) -> b.getTotalBilled().compareTo(a.getTotalBilled()))
                .collect(java.util.stream.Collectors.toList());
    }

    private boolean isActivePayment(com.restaurant.pos.order.domain.Payment p) {
        return !"N".equalsIgnoreCase(p.getIsactive())
                && !"VOID".equalsIgnoreCase(p.getDocStatus()) && !"VOIDED".equalsIgnoreCase(p.getDocStatus());
    }

    /**
     * Actual per-method amounts for MIXED purchase orders, keyed by order id. Current orders have one
     * payment per method; older ones have a single MIXED payment with split rows. Orders with neither
     * are absent from the result.
     */
    private Map<UUID, Map<String, java.math.BigDecimal>> loadMixedSplitsByOrder(List<Order> orders) {
        List<UUID> mixedIds = orders.stream()
                .filter(o -> o.getPaymentMethod() != null && "MIXED".equalsIgnoreCase(o.getPaymentMethod().trim()))
                .map(Order::getId)
                .toList();
        if (mixedIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Map<String, java.math.BigDecimal>> result = new java.util.HashMap<>();
        Map<UUID, UUID> legacyPaymentToOrder = new java.util.HashMap<>();
        java.util.Set<UUID> perMethodOrders = new java.util.HashSet<>();
        for (com.restaurant.pos.order.domain.Payment p : paymentRepository.findByOrderIdIn(mixedIds)) {
            if (!isActivePayment(p) || p.getOrderId() == null) {
                continue;
            }
            if ("MIXED".equalsIgnoreCase(p.getPaymentMethod())) {
                legacyPaymentToOrder.put(p.getId(), p.getOrderId());
            } else if (p.getAmountPaid() != null) {
                String m = p.getPaymentMethod() != null ? p.getPaymentMethod().trim().toUpperCase() : "CASH";
                perMethodOrders.add(p.getOrderId());
                result.computeIfAbsent(p.getOrderId(), k -> new java.util.LinkedHashMap<>())
                        .merge(m, p.getAmountPaid(), java.math.BigDecimal::add);
            }
        }
        if (!legacyPaymentToOrder.isEmpty()) {
            for (com.restaurant.pos.order.domain.PaymentSplit s
                    : paymentSplitRepository.findByPaymentIdInOrderByCreatedAtAsc(legacyPaymentToOrder.keySet())) {
                UUID orderId = legacyPaymentToOrder.get(s.getPaymentId());
                if (orderId == null || s.getAmount() == null || perMethodOrders.contains(orderId)) {
                    continue;
                }
                String m = s.getPaymentMethod() != null ? s.getPaymentMethod().trim().toUpperCase() : "CASH";
                result.computeIfAbsent(orderId, k -> new java.util.LinkedHashMap<>())
                        .merge(m, s.getAmount(), java.math.BigDecimal::add);
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<com.restaurant.pos.order.dto.report.PaymentBreakdownDto> getPurchasePaymentBreakdown(
            java.time.Instant from, java.time.Instant to, UUID orgId, UUID vendorId, UUID warehouseId) {
        List<Order> orders = fetchFilteredPurchaseOrders(from, to, orgId, vendorId, warehouseId, false);

        java.util.Map<String, java.math.BigDecimal[]> methodMap = new java.util.LinkedHashMap<>();
        java.math.BigDecimal totalAllPurchases = java.math.BigDecimal.ZERO;

        Map<UUID, Map<String, java.math.BigDecimal>> mixedSplitsByOrder = loadMixedSplitsByOrder(orders);

        for (Order o : orders) {
            String status = o.getOrderStatus() != null ? o.getOrderStatus().toUpperCase() : "";
            if ("VOID".equals(status) || "CANCELLED".equals(status)) {
                continue;
            }

            String method = o.getPaymentMethod();
            if (method == null || method.isBlank()) {
                method = "CREDIT";
            } else {
                method = method.trim().toUpperCase();
            }

            java.math.BigDecimal amount = safe(o.getGrandTotal());
            totalAllPurchases = totalAllPurchases.add(amount);

            // MIXED: report the amounts actually paid per method, not the combined total.
            Map<String, java.math.BigDecimal> splits = mixedSplitsByOrder.get(o.getId());
            if ("MIXED".equals(method) && splits != null && !splits.isEmpty()) {
                for (Map.Entry<String, java.math.BigDecimal> s : splits.entrySet()) {
                    java.math.BigDecimal[] entry = methodMap.computeIfAbsent(s.getKey(),
                            k -> new java.math.BigDecimal[]{java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO});
                    entry[0] = entry[0].add(java.math.BigDecimal.ONE);
                    entry[1] = entry[1].add(s.getValue());
                }
                continue;
            }

            methodMap.computeIfAbsent(method, k -> new java.math.BigDecimal[]{java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO});
            java.math.BigDecimal[] entry = methodMap.get(method);
            entry[0] = entry[0].add(java.math.BigDecimal.ONE);
            entry[1] = entry[1].add(amount);
        }

        final java.math.BigDecimal grandTotal = totalAllPurchases;
        return methodMap.entrySet().stream()
                .map(e -> {
                    java.math.BigDecimal count = e.getValue()[0];
                    java.math.BigDecimal amount = e.getValue()[1];
                    java.math.BigDecimal pct = (grandTotal.compareTo(java.math.BigDecimal.ZERO) > 0)
                            ? amount.multiply(java.math.BigDecimal.valueOf(100)).divide(grandTotal, 2, java.math.RoundingMode.HALF_UP)
                            : java.math.BigDecimal.ZERO;

                    return com.restaurant.pos.order.dto.report.PaymentBreakdownDto.builder()
                            .paymentMethod(e.getKey())
                            .orderCount(count.longValue())
                            .totalAmount(amount)
                            .percentage(pct)
                            .build();
                })
                .sorted((a, b) -> b.getTotalAmount().compareTo(a.getTotalAmount()))
                .collect(java.util.stream.Collectors.toList());
    }

    /**
     * Line-level India GST purchase register (inward supplies) for GSTR-2B reconciliation / ITC filing.
     * Excludes DRAFT, VOID and CANCELLED purchases.
     */
    @Transactional(readOnly = true)
    public List<com.restaurant.pos.purchase.dto.PurchaseGstRegisterRowDto> getPurchaseGstRegister(
            java.time.Instant from, java.time.Instant to, UUID orgId, UUID vendorId, UUID warehouseId) {
        List<Order> orders = fetchFilteredPurchaseOrders(from, to, orgId, vendorId, warehouseId, true);
        UUID clientId = TenantContext.getCurrentTenant();

        java.util.Set<UUID> vendorIds = new java.util.HashSet<>();
        java.util.Set<UUID> productIds = new java.util.HashSet<>();
        java.util.Set<UUID> orgIds = new java.util.HashSet<>();
        for (Order o : orders) {
            if (o.getVendorId() != null) vendorIds.add(o.getVendorId());
            if (o.getOrgId() != null) orgIds.add(o.getOrgId());
            if (o.getLines() != null) {
                o.getLines().forEach(l -> { if (l.getProductId() != null) productIds.add(l.getProductId()); });
            }
        }

        Map<UUID, com.restaurant.pos.purchasing.domain.Vendor> vendors = new HashMap<>();
        vendorRepository.findAllById(vendorIds).forEach(v -> {
            if (clientId == null || clientId.equals(v.getClientId())) vendors.put(v.getId(), v);
        });
        Map<UUID, com.restaurant.pos.product.domain.Product> products = new HashMap<>();
        productRepository.findAllById(productIds).forEach(p -> {
            if (clientId == null || clientId.equals(p.getClientId())) products.put(p.getId(), p);
        });
        Map<UUID, com.restaurant.pos.client.domain.Organization> orgs = new HashMap<>();
        organizationRepository.findAllById(orgIds).forEach(org -> {
            if (clientId == null || clientId.equals(org.getClientId())) orgs.put(org.getId(), org);
        });

        return com.restaurant.pos.purchase.gst.PurchaseGstRegisterBuilder.build(
                orders, vendors, products, orgs, clientGstin(clientId), currencyDp(orgId));
    }

    private String clientGstin(UUID clientId) {
        if (clientId == null) return null;
        return clientRepository.findById(clientId).map(com.restaurant.pos.client.domain.Client::getGstNumber).orElse(null);
    }
}
