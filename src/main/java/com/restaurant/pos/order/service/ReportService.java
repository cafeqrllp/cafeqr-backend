package com.restaurant.pos.order.service;

import com.restaurant.pos.common.service.CurrencyScaleService;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.common.util.SecurityUtils;
import com.restaurant.pos.accounting.dto.AccountingSummaryDto;
import com.restaurant.pos.accounting.service.AccountingPostingService;
import com.restaurant.pos.accounting.service.AccountingService;
import com.restaurant.pos.client.domain.Organization;
import com.restaurant.pos.client.repository.OrganizationRepository;
import com.restaurant.pos.invoice.domain.Invoice;
import com.restaurant.pos.invoice.domain.InvoiceType;
import com.restaurant.pos.invoice.repository.InvoiceRepository;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.domain.Payment;
import com.restaurant.pos.order.domain.PaymentSplit;
import com.restaurant.pos.order.dto.OrderCustomerDto;
import com.restaurant.pos.order.dto.report.*;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.order.repository.PaymentRepository;
import com.restaurant.pos.order.repository.PaymentSplitRepository;
import com.restaurant.pos.purchasing.domain.Customer;
import com.restaurant.pos.purchasing.repository.CustomerRepository;
import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.repository.ProductRepository;
import com.restaurant.pos.expense.domain.Expense;
import com.restaurant.pos.expense.repository.ExpenseRepository;
import com.restaurant.pos.credit.query.CreditQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReportService {

    private final OrderRepository orderRepository;
    private final InvoiceRepository invoiceRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentSplitRepository paymentSplitRepository;
    private final CustomerRepository customerRepository;
    private final AccountingPostingService accountingPostingService;
    private final AccountingService accountingService;
    private final OrganizationRepository organizationRepository;
    private final com.restaurant.pos.client.repository.ClientRepository clientRepository;
    private final com.restaurant.pos.common.context.TimezoneResolver timezoneResolver;
    private final ProductRepository productRepository;
    private final com.restaurant.pos.costing.query.CostingQueryService costingQueryService;
    private final ExpenseRepository expenseRepository;
    private final CreditQueryService creditService;
    private final OrderService orderService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final CurrencyScaleService currencyScale;
    private final OrderTableService orderTableService;


    // ─── Sales Summary ──────────────────────────────────────────────────────

    public SalesSummaryDto getSalesSummary(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrders(from, to, orgId, terminalId);

        long totalOrders = orders.size();
        BigDecimal totalRevenue = BigDecimal.ZERO;
        BigDecimal totalTax = BigDecimal.ZERO;
        BigDecimal totalDiscount = BigDecimal.ZERO;
        BigDecimal grandTotal = BigDecimal.ZERO;
        BigDecimal totalRoundOff = BigDecimal.ZERO;
        long itemsSold = 0;

        for (Order o : orders) {
            totalRevenue = totalRevenue.add(safe(o.getTotalAmount()));
            totalTax = totalTax.add(safe(o.getTotalTaxAmount()));
            totalDiscount = totalDiscount.add(accountingService.calculateTaxExclusiveDiscount(o));
            grandTotal = grandTotal.add(safe(o.getGrandTotal()));
            totalRoundOff = totalRoundOff.add(safe(o.getRoundOffAmount()));

            if (o.getLines() != null) {
                for (OrderLine line : o.getLines()) {
                    if (line.isActive()) {
                        itemsSold += safe(line.getQuantity()).longValue();
                    }
                }
            }
        }

        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);
        int dp = currencyScale.decimalPlaces(clientId, resolvedOrgId);

        BigDecimal avg = totalOrders > 0
                ? grandTotal.divide(BigDecimal.valueOf(totalOrders), dp, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        return SalesSummaryDto.builder()
                .totalOrders(totalOrders)
                .totalRevenue(totalRevenue)
                .avgOrderValue(avg)
                .itemsSold(itemsSold)
                .totalTax(totalTax)
                .totalDiscount(totalDiscount)
                .grandTotal(grandTotal)
                .totalRoundOff(totalRoundOff)
                .build();
    }

    // ─── Sales Orders (with lines) ──────────────────────────────────────────

    public List<OrderReportDto> getSalesOrders(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrders(from, to, orgId, terminalId);
        UUID clientId = TenantContext.getCurrentTenant();
        Map<UUID, List<OrderCustomerDto>> customerMap = batchLinkedCustomers(orders, clientId);

        return orders.stream().map(o -> {
            List<OrderReportDto.OrderLineReportDto> lines = (o.getLines() == null) ? List.of()
                    : o.getLines().stream()
                        .filter(OrderLine::isActive)
                        .map(l -> OrderReportDto.OrderLineReportDto.builder()
                                .productId(l.getProductId())
                                .productName(l.getProductName())
                                .categoryName(l.getCategoryName())
                                .quantity(safe(l.getQuantity()))
                                .unitPrice(safe(l.getUnitPrice()))
                                .taxRate(safe(l.getTaxRate()))
                                .taxAmount(safe(l.getTaxAmount()))
                                .discountAmount(safe(l.getDiscountAmount()))
                                .lineTotal(safe(l.getLineTotal()))
                                .build())
                        .collect(Collectors.toList());

            Instant od = o.getOrderDate();
            List<OrderCustomerDto> customers = customerMap.getOrDefault(o.getId(), List.of());
            return OrderReportDto.builder()
                    .id(o.getId())
                    .orderNo(o.getOrderNo())
                    .invoiceNo(o.getInvoiceNo())
                    .paymentNo(o.getPaymentNo())
                    .orderStatus(o.getOrderStatus())
                    .paymentStatus(o.getPaymentStatus())
                    .fulfillmentType(o.getFulfillmentType())
                    .tableNumber(o.getTableNumber())
                    .customerName(customerDisplay(customers))
                    .customerPhone(customerPhoneDisplay(customers))
                    .customers(customers)
                    .totalAmount(safe(o.getTotalAmount()))
                    .totalTaxAmount(safe(o.getTotalTaxAmount()))
                    .totalDiscountAmount(safe(o.getTotalDiscountAmount()))
                    .grandTotal(safe(o.getGrandTotal()))
                    .orderDate(od)
                    .createdAt(o.getCreatedAt() != null ? o.getCreatedAt().toInstant(java.time.ZoneOffset.UTC) : null)
                    .lines(lines)
                    .build();
        }).collect(Collectors.toList());
    }

    // ─── Unified Sales + Invoices ───────────────────────────────────────────

    public List<SalesInvoiceReportDto> getSalesInvoices(Instant from, Instant to, String filterType, UUID orgId, UUID terminalId) {
        List<Order> saleOrders = fetchSaleOrders(from, to, orgId, terminalId);
        List<Invoice> customerInvoices = fetchCustomerInvoices(from, to, orgId, terminalId);

        Set<UUID> allOrderIds = new HashSet<>();
        for (Order o : saleOrders) {
            allOrderIds.add(o.getId());
        }
        for (Invoice inv : customerInvoices) {
            if (inv.getOrderId() != null) {
                allOrderIds.add(inv.getOrderId());
            }
        }

        // Batch fetch invoices
        Map<UUID, List<Invoice>> invoicesByOrderMap = new HashMap<>();
        if (!allOrderIds.isEmpty()) {
            invoiceRepository.findByOrderIdIn(allOrderIds).forEach(inv -> {
                if (inv.getOrderId() != null) {
                    invoicesByOrderMap.computeIfAbsent(inv.getOrderId(), k -> new ArrayList<>()).add(inv);
                }
            });
        }

        // Batch fetch payments
        Map<UUID, List<Payment>> paymentsByOrderMap = new HashMap<>();
        if (!allOrderIds.isEmpty()) {
            paymentRepository.findByOrderIdIn(allOrderIds).forEach(pay -> {
                if (pay.getOrderId() != null) {
                    paymentsByOrderMap.computeIfAbsent(pay.getOrderId(), k -> new ArrayList<>()).add(pay);
                }
            });
        }

        // Batch fetch orders not in saleOrders (for linked customer invoices)
        Set<UUID> missingOrderIds = new HashSet<>();
        Set<UUID> includedOrderIds = new HashSet<>();
        for (Order o : saleOrders) {
            includedOrderIds.add(o.getId());
        }
        for (Invoice inv : customerInvoices) {
            UUID orderId = inv.getOrderId();
            if (orderId != null && !includedOrderIds.contains(orderId)) {
                missingOrderIds.add(orderId);
            }
        }

        Map<UUID, Order> orderLookupMap = new HashMap<>();
        for (Order o : saleOrders) {
            orderLookupMap.put(o.getId(), o);
        }
        if (!missingOrderIds.isEmpty()) {
            orderRepository.findAllById(missingOrderIds).forEach(o -> orderLookupMap.put(o.getId(), o));
        }

        // Batch fetch customer mappings for all orders
        UUID clientId = TenantContext.getCurrentTenant();
        Map<UUID, List<OrderCustomerDto>> customerMap = batchLinkedCustomers(orderLookupMap.values(), clientId);

        List<SalesInvoiceReportDto> rows = new ArrayList<>();

        for (Order order : saleOrders) {
            Invoice invoice = selectDisplayInvoice(invoicesByOrderMap.get(order.getId()));
            List<Payment> payments = paymentsByOrderMap.get(order.getId());
            SalesInvoiceReportDto row = buildSalesInvoiceRow(order, invoice, payments, true, customerMap);
            if (matchesSalesInvoiceFilter(row, filterType)) {
                rows.add(row);
            }
        }

        for (Invoice invoice : customerInvoices) {
            UUID orderId = invoice.getOrderId();
            if (orderId != null && includedOrderIds.contains(orderId)) {
                continue;
            }

            Order linkedOrder = orderId != null ? orderLookupMap.get(orderId) : null;
            if (linkedOrder != null && linkedOrder.getOrderType() != OrderType.SALE) {
                continue;
            }

            List<Payment> payments = orderId != null ? paymentsByOrderMap.get(orderId) : null;
            SalesInvoiceReportDto row = buildSalesInvoiceRow(linkedOrder, invoice, payments, false, customerMap);
            if (matchesSalesInvoiceFilter(row, filterType)) {
                rows.add(row);
            }
        }

        Map<UUID, String> tableLabels = orderTableService.invoiceTableLabels(orderLookupMap.values());
        for (SalesInvoiceReportDto row : rows) {
            row.setTableLabel(row.getOrderId() != null
                    ? tableLabels.getOrDefault(row.getOrderId(), row.getTableNumber())
                    : row.getTableNumber());
        }

        List<SalesInvoiceReportDto> sortedRows = rows.stream()
                .sorted(Comparator.comparing(
                        SalesInvoiceReportDto::getTransactionDate,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .collect(Collectors.toList());
        attachBranchDetails(sortedRows);
        return sortedRows;
    }

    // ─── Item-wise Sales ────────────────────────────────────────────────────

    public List<ItemSalesDto> getItemWiseSales(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrders(from, to, orgId, terminalId);

        Map<String, BigDecimal[]> itemMap = new LinkedHashMap<>();
        Map<String, Integer> itemPrecisionMap = new LinkedHashMap<>();

        for (Order o : orders) {
            if (o.getLines() == null) continue;
            for (OrderLine line : o.getLines()) {
                if (!line.isActive()) continue;
                String name = line.getProductName() != null ? line.getProductName() : "Unknown Item";
                String cat = line.getCategoryName() != null ? line.getCategoryName() : "Uncategorized";
                String key = name + "|||" + cat;

                itemMap.computeIfAbsent(key, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                BigDecimal[] vals = itemMap.get(key);
                vals[0] = vals[0].add(safe(line.getQuantity()));
                vals[1] = vals[1].add(safe(line.getLineTotal()));
                if (line.getUomPrecision() != null) {
                    itemPrecisionMap.put(key, line.getUomPrecision());
                }
            }
        }

        return itemMap.entrySet().stream()
                .map(e -> {
                    String[] parts = e.getKey().split("\\|\\|\\|", 2);
                    return ItemSalesDto.builder()
                            .productName(parts[0])
                            .categoryName(parts.length > 1 ? parts[1] : "Uncategorized")
                            .quantitySold(e.getValue()[0])
                            .revenue(e.getValue()[1])
                            .uomPrecision(itemPrecisionMap.get(e.getKey()))
                            .build();
                })
                .sorted((a, b) -> b.getRevenue().compareTo(a.getRevenue()))
                .collect(Collectors.toList());
    }

    // ─── Payment Breakdown ──────────────────────────────────────────────────

    public List<PaymentBreakdownDto> getPaymentBreakdown(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrdersLightweight(from, to, orgId, terminalId);
        return getPaymentBreakdown(orders);
    }

    public List<PaymentBreakdownDto> getPaymentBreakdown(List<Order> orders) {
        int dp = orders.isEmpty()
                ? CurrencyScaleService.FALLBACK_DECIMAL_PLACES
                : currencyScale.decimalPlaces(orders.get(0).getClientId(), orders.get(0).getOrgId());
        BigDecimal totalRevenue = BigDecimal.ZERO;
        Map<String, BigDecimal[]> payMethodMap = new LinkedHashMap<>();
        Map<UUID, List<Payment>> paymentsByOrder = new LinkedHashMap<>();
        List<Payment> activePayments = new ArrayList<>();

        List<UUID> orderIds = orders.stream()
                .map(Order::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        if (!orderIds.isEmpty()) {
            paymentRepository.findByOrderIdIn(orderIds).forEach(pay -> {
                if (pay.getOrderId() != null && isActivePayment(pay)) {
                    paymentsByOrder.computeIfAbsent(pay.getOrderId(), k -> new ArrayList<>()).add(pay);
                    activePayments.add(pay);
                }
            });
        }

        for (Order o : orders) {
            totalRevenue = totalRevenue.add(safe(o.getGrandTotal()));
        }

        Set<UUID> paymentIds = activePayments.stream()
                .map(Payment::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<UUID, List<PaymentSplit>> splitsByPaymentId = paymentIds.isEmpty()
                ? Map.of()
                : paymentSplitRepository.findByPaymentIdInOrderByCreatedAtAsc(paymentIds).stream()
                        .collect(Collectors.groupingBy(PaymentSplit::getPaymentId, LinkedHashMap::new, Collectors.toList()));

        for (Order o : orders) {
            List<Payment> payments = paymentsByOrder.getOrDefault(o.getId(), List.of());
            if (payments.isEmpty()) {
                String fallbackMethod = Boolean.TRUE.equals(o.getIsCredit()) ? "CREDIT" : "UNASSIGNED";
                addPaymentBreakdownBucket(payMethodMap, fallbackMethod, safe(o.getGrandTotal()));
            } else {
                for (Payment p : payments) {
                    List<PaymentSplit> splits = splitsByPaymentId.getOrDefault(p.getId(), List.of());
                    if (splits.isEmpty()) {
                        String method = normalizeReportPaymentMethod(p.getPaymentMethod());
                        if ("MIXED".equalsIgnoreCase(method)) {
                            BigDecimal half = safe(p.getAmountPaid()).divide(BigDecimal.valueOf(2), dp, RoundingMode.HALF_UP);
                            BigDecimal remaining = safe(p.getAmountPaid()).subtract(half);
                            addPaymentBreakdownBucket(payMethodMap, "CASH", half);
                            addPaymentBreakdownBucket(payMethodMap, "ONLINE", remaining);
                        } else {
                            addPaymentBreakdownBucket(payMethodMap, method, safe(p.getAmountPaid()));
                        }
                    } else {
                        for (PaymentSplit split : splits) {
                            addPaymentBreakdownBucket(payMethodMap, normalizeReportPaymentMethod(split.getPaymentMethod()), safe(split.getAmount()));
                        }
                    }
                }
            }
        }

        BigDecimal finalTotal = totalRevenue;
        return payMethodMap.entrySet().stream()
                .map(e -> PaymentBreakdownDto.builder()
                        .paymentMethod(e.getKey())
                        .orderCount(e.getValue()[0].longValue())
                        .totalAmount(e.getValue()[1])
                        .percentage(finalTotal.compareTo(BigDecimal.ZERO) > 0
                                ? e.getValue()[1].multiply(BigDecimal.valueOf(100)).divide(finalTotal, 1, RoundingMode.HALF_UP)
                                : BigDecimal.ZERO)
                        .build())
                .sorted((a, b) -> b.getTotalAmount().compareTo(a.getTotalAmount()))
                .collect(Collectors.toList());
    }

    // ─── Tax Summary ────────────────────────────────────────────────────────

    public List<TaxSummaryDto> getTaxSummary(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrders(from, to, orgId, terminalId);

        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);
        int dp = currencyScale.decimalPlaces(clientId, resolvedOrgId);

        Map<BigDecimal, BigDecimal[]> taxMap = new TreeMap<>();

        for (Order o : orders) {
            if (o.getLines() == null) continue;
            for (OrderLine line : o.getLines()) {
                if (!line.isActive()) continue;
                BigDecimal rate = safe(line.getTaxRate());
                BigDecimal taxable = safe(line.getLineTotal()).subtract(safe(line.getTaxAmount()));
                BigDecimal tax = safe(line.getTaxAmount());

                taxMap.computeIfAbsent(rate, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
                BigDecimal[] vals = taxMap.get(rate);
                vals[0] = vals[0].add(taxable);
                vals[1] = vals[1].add(tax);
                vals[2] = vals[2].add(BigDecimal.ONE);
            }
        }

        return taxMap.entrySet().stream()
                .map(e -> {
                    BigDecimal halfTax = e.getValue()[1].divide(BigDecimal.valueOf(2), dp, RoundingMode.HALF_UP);
                    return TaxSummaryDto.builder()
                            .taxRate(e.getKey())
                            .taxableAmount(e.getValue()[0])
                            .cgst(halfTax)
                            .sgst(halfTax)
                            .totalTax(e.getValue()[1])
                            .lineCount(e.getValue()[2].longValue())
                            .build();
                })
                .collect(Collectors.toList());
    }

    // ─── Hourly Sales ───────────────────────────────────────────────────────

    public List<HourlySalesDto> getHourlySales(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrdersLightweight(from, to, orgId, terminalId);

        Map<Integer, BigDecimal[]> hourlyMap = new TreeMap<>();
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = orgId != null ? orgId : TenantContext.getCurrentOrg();
        ZoneId zoneId = timezoneResolver.resolveTimezone(clientId, resolvedOrgId);

        for (Order o : orders) {
            Instant orderTime = o.getOrderDate() != null ? o.getOrderDate() : o.getCreatedAt().atZone(zoneId).toInstant();
            int hour = LocalDateTime.ofInstant(orderTime, zoneId).getHour();
            hourlyMap.computeIfAbsent(hour, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            BigDecimal[] vals = hourlyMap.get(hour);
            vals[0] = vals[0].add(BigDecimal.ONE);
            vals[1] = vals[1].add(safe(o.getGrandTotal()));
        }

        return hourlyMap.entrySet().stream()
                .map(e -> HourlySalesDto.builder()
                        .hour(e.getKey())
                        .hourLabel(String.format("%02d:00", e.getKey()))
                        .orderCount(e.getValue()[0].longValue())
                        .totalAmount(e.getValue()[1])
                        .build())
                .collect(Collectors.toList());
    }

    // ─── Order-type-wise sales history ──────────────────────────────────────

    public List<OrderTypeSalesDto> getOrderTypeSalesHistory(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrdersLightweight(from, to, orgId, terminalId);

        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = orgId != null ? orgId : TenantContext.getCurrentOrg();
        ZoneId zoneId = timezoneResolver.resolveTimezone(clientId, resolvedOrgId);

        // key: date|orderType -> [count, amount]
        Map<String, BigDecimal[]> buckets = new TreeMap<>();
        for (Order o : orders) {
            Instant orderTime = o.getOrderDate() != null ? o.getOrderDate() : o.getCreatedAt().atZone(zoneId).toInstant();
            String date = LocalDateTime.ofInstant(orderTime, zoneId).toLocalDate().toString();
            String type = o.getFulfillmentType() == null || o.getFulfillmentType().isBlank()
                    ? "DINE_IN" : o.getFulfillmentType().trim().toUpperCase();
            BigDecimal[] vals = buckets.computeIfAbsent(date + "|" + type,
                    k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            vals[0] = vals[0].add(BigDecimal.ONE);
            vals[1] = vals[1].add(safe(o.getGrandTotal()));
        }

        return buckets.entrySet().stream()
                .map(e -> {
                    String[] parts = e.getKey().split("\\|", 2);
                    return OrderTypeSalesDto.builder()
                            .date(parts[0])
                            .orderType(parts[1])
                            .orderCount(e.getValue()[0].longValue())
                            .totalAmount(e.getValue()[1])
                            .build();
                })
                .collect(Collectors.toList());
    }

    // ─── Invoices (with filter) ─────────────────────────────────────────────

    public List<InvoiceReportDto> getInvoices(Instant from, Instant to, String filterType, UUID orgId, UUID terminalId) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);

        // invoiceDate is LocalDateTime — convert Instant to LocalDateTime for comparison using branch timezone
        ZoneId zoneId = timezoneResolver.resolveTimezone(clientId, resolvedOrgId);
        LocalDateTime ldFrom = from != null ? LocalDateTime.ofInstant(from, zoneId) : null;
        LocalDateTime ldTo = to != null ? LocalDateTime.ofInstant(to, zoneId) : null;

        // Push filtering to database via Specification — avoids loading all invoices into memory
        String ft = filterType != null ? filterType.toUpperCase() : "ALL";

        List<Invoice> filtered = invoiceRepository.findAll((root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("clientId"), clientId));
            if (resolvedOrgId != null) {
                predicates.add(cb.equal(root.get("orgId"), resolvedOrgId));
            }
            if (terminalId != null) {
                predicates.add(cb.equal(root.get("terminalId"), terminalId));
            }
            if (ldFrom != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("invoiceDate"), ldFrom));
            }
            if (ldTo != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("invoiceDate"), ldTo));
            }

            // Apply filter at database level instead of in-memory
            if ("PAID".equals(ft)) {
                predicates.add(cb.equal(cb.upper(root.get("status")), "PAID"));
                predicates.add(cb.or(cb.isNull(root.get("isCredit")), cb.equal(root.get("isCredit"), false)));
                predicates.add(cb.notEqual(cb.upper(cb.coalesce(root.get("isactive"), cb.literal("Y"))), "N"));
            } else if ("CREDIT".equals(ft)) {
                predicates.add(cb.or(
                    cb.equal(root.get("isCredit"), true),
                    cb.equal(cb.upper(root.get("status")), "UNPAID")
                ));
                predicates.add(cb.notEqual(cb.upper(cb.coalesce(root.get("status"), cb.literal("ACTIVE"))), "VOID"));
                predicates.add(cb.notEqual(cb.upper(cb.coalesce(root.get("isactive"), cb.literal("Y"))), "N"));
            } else if ("VOIDED".equals(ft)) {
                predicates.add(cb.or(
                    cb.equal(cb.upper(root.get("status")), "VOID"),
                    cb.equal(cb.upper(cb.coalesce(root.get("isactive"), cb.literal("Y"))), "N")
                ));
            } else {
                // ALL — exclude voided
                predicates.add(cb.notEqual(cb.upper(cb.coalesce(root.get("status"), cb.literal("ACTIVE"))), "VOID"));
                predicates.add(cb.notEqual(cb.upper(cb.coalesce(root.get("isactive"), cb.literal("Y"))), "N"));
            }

            query.orderBy(cb.desc(root.get("invoiceDate")));
            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        });

        Set<UUID> orderIds = filtered.stream()
                .map(Invoice::getOrderId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<UUID, List<Payment>> paymentsByOrderMap = new HashMap<>();
        if (!orderIds.isEmpty()) {
            paymentRepository.findByOrderIdIn(orderIds).forEach(pay -> {
                if (pay.getOrderId() != null) {
                    paymentsByOrderMap.computeIfAbsent(pay.getOrderId(), k -> new ArrayList<>()).add(pay);
                }
            });
        }

        Map<UUID, Order> orderMap = new HashMap<>();
        if (!orderIds.isEmpty()) {
            orderRepository.findAllById(orderIds).forEach(o -> orderMap.put(o.getId(), o));
        }

        Map<UUID, List<OrderCustomerDto>> customerMap = batchLinkedCustomers(orderMap.values(), clientId);

        return filtered.stream().map(inv -> {
            String paymentMethod = null;
            String paymentNo = null;
            String customerName = null;

            if (inv.getOrderId() != null) {
                List<Payment> payments = paymentsByOrderMap.getOrDefault(inv.getOrderId(), List.of());
                Order linkedOrder = orderMap.get(inv.getOrderId());
                paymentMethod = resolveCombinedPaymentMethod(payments, linkedOrder);
                if (!payments.isEmpty()) {
                    Payment latest = payments.get(payments.size() - 1);
                    paymentNo = latest.getReferenceNo();
                }
                if (linkedOrder != null) {
                    customerName = customerDisplay(customerMap.getOrDefault(linkedOrder.getId(), List.of()));
                }
            }
            if (paymentMethod == null || paymentMethod.isBlank()) {
                if (inv.getCreditCustomerId() != null || "CREDIT".equalsIgnoreCase(inv.getInvoiceType() != null ? inv.getInvoiceType().name() : null)) {
                    paymentMethod = "CREDIT";
                }
            }

            return InvoiceReportDto.builder()
                    .id(inv.getId())
                    .orderId(inv.getOrderId())
                    .invoiceNo(inv.getInvoiceNo())
                    .invoiceType(inv.getInvoiceType() != null ? inv.getInvoiceType().name() : null)
                    .status(inv.getStatus())
                    .docStatus(inv.getDocStatus())
                    .totalAmount(safe(inv.getTotalAmount()))
                    .amountDue(safe(inv.getAmountDue()))
                    .customerName(customerName)
                    .paymentMethod(paymentMethod)
                    .paymentNo(paymentNo)
                    .invoiceDate(inv.getInvoiceDate())
                    .description(inv.getDescription())
                    .reference(inv.getReference())
                    .originalInvoiceId(inv.getOriginalInvoiceId())
                    .build();
        }).collect(Collectors.toList());
    }

    // ─── Profit & Loss ──────────────────────────────────────────────────────

    public ProfitLossDto getProfitLoss(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrders(from, to, orgId, terminalId);

        BigDecimal grossSales = BigDecimal.ZERO;
        BigDecimal discounts = BigDecimal.ZERO;
        BigDecimal outputTax = BigDecimal.ZERO;
        BigDecimal roundOff = BigDecimal.ZERO;
        BigDecimal billedTotal = BigDecimal.ZERO;
        BigDecimal cogs = BigDecimal.ZERO;

        List<UUID> productIds = orders.stream()
                .filter(o -> o.getLines() != null)
                .flatMap(o -> o.getLines().stream())
                .filter(line -> line != null && line.isActive() && line.getProductId() != null)
                .map(OrderLine::getProductId)
                .distinct()
                .collect(Collectors.toList());

        Map<UUID, Product> productMap = new HashMap<>();
        if (!productIds.isEmpty()) {
            productRepository.findByIdIn(productIds).forEach(p -> productMap.put(p.getId(), p));
        }

        // Actual COGS from costed stock movements; orders without them fall back to product cost.
        Map<UUID, BigDecimal> actualCogs = costingQueryService.saleCostByOrder(orders.stream()
                .map(Order::getId).filter(Objects::nonNull).collect(Collectors.toList()));
        UUID costOrgId = orgId != null ? orgId : TenantContext.getCurrentOrg();
        Map<String, BigDecimal> currentCosts = costingQueryService.currentCosts(costOrgId, productIds);

        for (Order o : orders) {
            billedTotal = billedTotal.add(safe(o.getGrandTotal()));
            discounts = discounts.add(accountingService.calculateTaxExclusiveDiscount(o));
            outputTax = outputTax.add(safe(o.getTotalTaxAmount()));
            roundOff = roundOff.add(safe(o.getRoundOffAmount()));

            BigDecimal orderCogs = o.getId() != null ? actualCogs.get(o.getId()) : null;
            if (orderCogs != null) {
                cogs = cogs.add(orderCogs);
            } else if (o.getLines() != null) {
                for (OrderLine line : o.getLines()) {
                    if (line != null && line.isActive()) {
                        BigDecimal unitCost = BigDecimal.ZERO;
                        if (line.getProductId() != null) {
                            BigDecimal current = currentCosts.get(com.restaurant.pos.costing.query.CostingQueryService
                                    .key(line.getProductId(), line.getVariantId()));
                            Product p = productMap.get(line.getProductId());
                            if (current != null && current.signum() > 0) {
                                unitCost = current;
                            } else if (p != null && p.getCostPrice() != null) {
                                unitCost = p.getCostPrice();
                            }
                        }
                        cogs = cogs.add(safe(unitCost).multiply(safe(line.getQuantity())));
                    }
                }
            }
        }

        BigDecimal netSales = billedTotal.subtract(outputTax).subtract(roundOff);
        grossSales = netSales.add(discounts);

        // Operating expenses from stand-alone expenses table
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = orgId != null ? orgId : TenantContext.getCurrentOrg();
        List<Expense> expensesList = expenseRepository.findByClientIdAndOrgIdAndExpenseDateBetweenOrderByExpenseDateAsc(
                clientId, resolvedOrgId, from, to);

        BigDecimal operatingExpenses = expensesList.stream()
                .filter(e -> e != null && e.isActive() && !"VOID".equalsIgnoreCase(e.getDocStatus()))
                .map(Expense::getAmount)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal totalExpenses = cogs.add(operatingExpenses);
        BigDecimal netProfit = netSales.subtract(totalExpenses);

        // Payment breakdown collected
        BigDecimal paymentCollected = getPaymentBreakdown(orders).stream()
                .map(PaymentBreakdownDto::getTotalAmount)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal cashCollectedAfterExpenses = paymentCollected.subtract(totalExpenses);

        // Credit outstanding from CreditService (safely switched with TenantContext orgId)
        UUID originalOrg = TenantContext.getCurrentOrg();
        boolean switched = false;
        if (resolvedOrgId != null && !Objects.equals(originalOrg, resolvedOrgId)) {
            TenantContext.setCurrentOrg(resolvedOrgId);
            switched = true;
        }
        BigDecimal creditOutstanding = BigDecimal.ZERO;
        try {
            if (creditService.isCreditEnabled()) {
                creditOutstanding = creditService.report(from, to).getOutstanding();
            }
        } catch (Exception ex) {
            log.warn("Failed to fetch credit report for operational P&L: {}", ex.getMessage());
        } finally {
            if (switched) {
                TenantContext.setCurrentOrg(originalOrg);
            }
        }

        return ProfitLossDto.builder()
                .grossSales(grossSales)
                .discounts(discounts)
                .netSales(netSales)
                .totalTax(outputTax)
                .inputTax(BigDecimal.ZERO)
                .cogsPurchases(cogs)
                .operatingExpenses(operatingExpenses)
                .totalExpenses(totalExpenses)
                .netProfit(netProfit)
                .creditOutstanding(safe(creditOutstanding))
                .netCashProfit(cashCollectedAfterExpenses)
                .cashCollectedAfterExpenses(cashCollectedAfterExpenses)
                .basis("OPERATIONAL_TRANSACTIONS")
                .build();
    }

    // ─── Void Invoice ───────────────────────────────────────────────────────

    @Transactional
    public Invoice voidInvoice(UUID invoiceId, String reason) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID invoiceOrgId = resolveReportOrgId(null);
        Invoice invoice = invoiceRepository.findByIdAndClientIdAndOrgId(invoiceId, clientId, invoiceOrgId)
                .orElseThrow(() -> new com.restaurant.pos.common.exception.ResourceNotFoundException("Invoice not found"));

        if ("VOID".equalsIgnoreCase(invoice.getStatus())) {
            throw new IllegalStateException("Invoice is already voided");
        }

        if (invoice.getOrderId() != null) {
            Optional<Order> linkedOrder = orderRepository.findById(invoice.getOrderId());
            if (linkedOrder.isPresent() && isSaleOrder(linkedOrder.get())) {
                voidSaleFinancialChain(linkedOrder.get(), reason);
                return invoiceRepository.findById(invoiceId).orElse(invoice);
            }
        }

        accountingPostingService.reverseInvoice(invoice, "Invoice voided");
        markInvoiceVoided(invoice, reason);
        return invoiceRepository.save(invoice);
    }

    // ─── Private Helpers ────────────────────────────────────────────────────

    private String resolveCombinedPaymentMethod(List<Payment> payments, Order order) {
        if (payments == null || payments.isEmpty()) {
            if (order != null) {
                if (Boolean.TRUE.equals(order.getIsCredit()) || "CREDIT".equalsIgnoreCase(order.getPaymentMethod())) {
                    return "CREDIT";
                }
                return order.getPaymentMethod();
            }
            return null;
        }
        Set<String> methods = new LinkedHashSet<>();
        for (Payment p : payments) {
            if (p != null && "Y".equalsIgnoreCase(p.getIsactive()) && !"VOID".equalsIgnoreCase(p.getDocStatus())) {
                String m = p.getPaymentMethod();
                if (m != null && !m.isBlank()) {
                    methods.add(m.trim());
                }
            }
        }
        if (methods.isEmpty()) {
            if (order != null) {
                if (Boolean.TRUE.equals(order.getIsCredit()) || "CREDIT".equalsIgnoreCase(order.getPaymentMethod())) {
                    return "CREDIT";
                }
                return order.getPaymentMethod();
            }
            return null;
        }
        return String.join(", ", methods);
    }

    private SalesInvoiceReportDto buildSalesInvoiceRow(Order order, Invoice invoice, List<Payment> payments, boolean preferOrderDate, Map<UUID, List<OrderCustomerDto>> customerMap) {
        Payment payment = latestPayment(payments);
        String paymentMethod = resolveCombinedPaymentMethod(payments, order);
        if (paymentMethod == null || paymentMethod.isBlank()) {
            if ((invoice != null && (invoice.getCreditCustomerId() != null || "CREDIT".equalsIgnoreCase(invoice.getInvoiceType() != null ? invoice.getInvoiceType().name() : null)))
                    || (order != null && (Boolean.TRUE.equals(order.getIsCredit()) || "CREDIT".equalsIgnoreCase(order.getPaymentMethod())))) {
                paymentMethod = "CREDIT";
            }
        }
        ZoneId zoneId = ZoneOffset.UTC;
        LocalDateTime orderDate = order != null && order.getOrderDate() != null
                ? LocalDateTime.ofInstant(order.getOrderDate(), zoneId)
                : null;
        LocalDateTime invoiceDate = invoice != null ? invoice.getInvoiceDate() : null;
        LocalDateTime createdAt = order != null ? order.getCreatedAt() : (invoice != null ? invoice.getCreatedAt() : null);
        LocalDateTime transactionDate = preferOrderDate
                ? firstDate(orderDate, invoiceDate, createdAt)
                : firstDate(invoiceDate, orderDate, createdAt);

        UUID orderId = order != null ? order.getId() : (invoice != null ? invoice.getOrderId() : null);
        UUID invoiceId = invoice != null ? invoice.getId() : null;
        String id = orderId != null ? orderId.toString() : (invoiceId != null ? invoiceId.toString() : UUID.randomUUID().toString());

        List<OrderCustomerDto> customers = (order != null && customerMap != null)
                ? customerMap.getOrDefault(order.getId(), List.of())
                : linkedCustomers(order);

        String voidReason = null;
        if (invoice != null && "VOID".equalsIgnoreCase(invoice.getStatus())) {
            String desc = invoice.getDescription();
            if (desc != null) {
                if (desc.startsWith("void: ")) {
                    int pipeIdx = desc.indexOf(" | ");
                    if (pipeIdx != -1) {
                        voidReason = desc.substring(6, pipeIdx);
                    } else {
                        voidReason = desc.substring(6);
                    }
                } else {
                    voidReason = desc;
                }
            }
        }
        if (voidReason == null && order != null && "CANCELLED".equalsIgnoreCase(order.getOrderStatus())) {
            String desc = order.getDescription();
            if (desc != null) {
                if (desc.startsWith("Voided via invoice: ")) {
                    voidReason = desc.substring("Voided via invoice: ".length());
                } else if (desc.startsWith("Cancel reason: ")) {
                    voidReason = desc.substring("Cancel reason: ".length());
                } else {
                    voidReason = desc;
                }
            }
        }

        return SalesInvoiceReportDto.builder()
                .id(id)
                .orderId(orderId)
                .invoiceId(invoiceId)
                .branchId(resolveBranchId(order, invoice))
                .orderNo(order != null ? order.getOrderNo() : null)
                .invoiceNo(invoice != null ? invoice.getInvoiceNo() : null)
                .paymentNo(payment != null ? payment.getReferenceNo() : (order != null ? order.getPaymentNo() : null))
                .orderStatus(order != null ? order.getOrderStatus() : null)
                .paymentStatus(order != null ? order.getPaymentStatus() : null)
                .invoiceStatus(invoice != null ? invoice.getStatus() : null)
                .invoiceDocStatus(invoice != null ? invoice.getDocStatus() : null)
                .fulfillmentType(order != null ? order.getFulfillmentType() : null)
                .tableNumber(order != null ? order.getTableNumber() : null)
                .customerName(customerDisplay(customers))
                .customerPhone(customerPhoneDisplay(customers))
                .customers(customers)
                .paymentMethod(paymentMethod)
                .totalAmount(order != null ? safe(order.getTotalAmount()) : (invoice != null ? safe(invoice.getTotalAmount()) : BigDecimal.ZERO))
                .totalTaxAmount(order != null ? safe(order.getTotalTaxAmount()) : BigDecimal.ZERO)
                .totalDiscountAmount(order != null ? safe(order.getTotalDiscountAmount()) : BigDecimal.ZERO)
                .grandTotal(order != null ? safe(order.getGrandTotal()) : (invoice != null ? safe(invoice.getTotalAmount()) : BigDecimal.ZERO))
                .amountDue(invoice != null ? safe(invoice.getAmountDue()) : null)
                .transactionDate(transactionDate)
                .orderDate(orderDate)
                .invoiceDate(invoiceDate)
                .createdAt(createdAt)
                .voidable(invoice != null && !isVoidStatus(invoice.getStatus()) && !isVoidStatus(invoice.getDocStatus()))
                .voidReason(voidReason)
                .lines(toSalesInvoiceLines(order, invoice))
                .build();
    }

    private UUID resolveBranchId(Order order, Invoice invoice) {
        if (order != null && order.getOrgId() != null) {
            return order.getOrgId();
        }
        return invoice != null ? invoice.getOrgId() : null;
    }

    private void attachBranchDetails(List<SalesInvoiceReportDto> rows) {
        Set<UUID> branchIds = rows.stream()
                .map(SalesInvoiceReportDto::getBranchId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (branchIds.isEmpty()) {
            return;
        }

        UUID clientId = TenantContext.getCurrentTenant();
        Map<UUID, Organization> branchesById = organizationRepository
                .findAllByClientIdAndIdIn(clientId, branchIds)
                .stream()
                .collect(Collectors.toMap(Organization::getId, branch -> branch, (left, right) -> left));

        rows.forEach(row -> {
            Organization branch = branchesById.get(row.getBranchId());
            if (branch != null) {
                row.setBranchName(branch.getName());
                row.setBranchCode(branch.getBranchCode());
            }
        });
    }

    private List<SalesInvoiceReportDto.LineDto> toSalesInvoiceLines(Order order, Invoice invoice) {
        if (order != null && order.getLines() != null && !order.getLines().isEmpty()) {
            return order.getLines().stream()
                    .filter(OrderLine::isActive)
                    .map(line -> SalesInvoiceReportDto.LineDto.builder()
                            .productId(line.getProductId())
                            .productName(line.getProductName())
                            .categoryName(line.getCategoryName())
                            .quantity(safe(line.getQuantity()))
                            .unitPrice(safe(line.getUnitPrice()))
                            .taxRate(safe(line.getTaxRate()))
                            .taxAmount(safe(line.getTaxAmount()))
                            .discountAmount(safe(line.getDiscountAmount()))
                            .lineTotal(safe(line.getLineTotal()))
                            .taxCode(resolveLineTaxCode(line.getTaxCode(), line.getProductId()))
                            .build())
                    .collect(Collectors.toList());
        }
        if (invoice != null && invoice.getLines() != null && !invoice.getLines().isEmpty()) {
            return invoice.getLines().stream()
                    .filter(il -> "Y".equalsIgnoreCase(il.getIsactive()))
                    .map(line -> SalesInvoiceReportDto.LineDto.builder()
                            .productId(line.getProductId())
                            .productName(line.getProductName())
                            .categoryName(line.getCategoryName())
                            .quantity(safe(line.getQuantity()))
                            .unitPrice(safe(line.getUnitPrice()))
                            .taxRate(safe(line.getTaxRate()))
                            .taxAmount(safe(line.getTaxAmount()))
                            .discountAmount(safe(line.getDiscountAmount()))
                            .lineTotal(safe(line.getLineTotal()))
                            .taxCode(resolveLineTaxCode(line.getTaxCode(), line.getProductId()))
                            .build())
                    .collect(Collectors.toList());
        }
        return List.of();
    }

    private String resolveLineTaxCode(String taxCode, UUID productId) {
        if (taxCode != null && !taxCode.isBlank() && !taxCode.startsWith("GST_") && !taxCode.startsWith("TAX_")) {
            return taxCode;
        }
        if (productId != null && productRepository != null) {
            try {
                return productRepository.findById(productId)
                        .map(com.restaurant.pos.product.domain.Product::getTaxCode)
                        .filter(tc -> tc != null && !tc.isBlank() && !tc.startsWith("GST_") && !tc.startsWith("TAX_"))
                        .orElse(taxCode);
            } catch (Exception ignored) {}
        }
        return taxCode;
    }

    private List<OrderCustomerDto> linkedCustomers(Order order) {
        if (order == null || order.getId() == null || order.getClientId() == null) {
            return List.of();
        }
        List<Customer> customers = new ArrayList<>(customerRepository.findByClientIdAndOrderLink(
                order.getClientId(),
                orderNeedle(order.getId(), false),
                orderNeedle(order.getId(), true)
        ));
        if (customers.isEmpty() && order.getCustomerId() != null) {
            customerRepository.findByIdAndClientId(order.getCustomerId(), order.getClientId()).ifPresent(customers::add);
        }
        List<OrderCustomerDto> result = new ArrayList<>();
        for (int i = 0; i < customers.size(); i++) {
            Customer customer = customers.get(i);
            result.add(OrderCustomerDto.builder()
                    .id(customer.getId())
                    .name(customer.getName())
                    .phone(customer.getPhone())
                    .primary(isPrimaryForOrder(customer, order.getId()) || i == 0)
                    .build());
        }
        result.sort((a, b) -> Boolean.compare(!a.isPrimary(), !b.isPrimary()));
        return result;
    }

    private String customerDisplay(List<OrderCustomerDto> customers) {
        if (customers == null || customers.isEmpty()) {
            return null;
        }
        return customers.stream()
                .map(customer -> {
                    boolean hasName = customer.getName() != null && !customer.getName().isBlank();
                    boolean hasPhone = customer.getPhone() != null && !customer.getPhone().isBlank();
                    if (hasName && hasPhone) return customer.getName() + " (" + customer.getPhone() + ")";
                    if (hasName) return customer.getName();
                    return hasPhone ? customer.getPhone() : "";
                })
                .filter(text -> !text.isBlank())
                .collect(Collectors.joining(", "));
    }

    private String customerPhoneDisplay(List<OrderCustomerDto> customers) {
        if (customers == null || customers.isEmpty()) {
            return null;
        }
        return customers.stream()
                .map(OrderCustomerDto::getPhone)
                .filter(phone -> phone != null && !phone.isBlank())
                .collect(Collectors.joining(", "));
    }

    private boolean isPrimaryForOrder(Customer customer, UUID orderId) {
        if (orderId == null || customer.getOrderLinks() == null) {
            return false;
        }
        return customer.getOrderLinks().stream()
                .anyMatch(link -> Objects.equals(orderId, link.getOrderId()) && Boolean.TRUE.equals(link.getIsPrimary()));
    }

    private Map<UUID, List<Customer>> batchLinkedCustomerEntities(Collection<Order> orders, UUID clientId) {
        if (orders == null || orders.isEmpty()) {
            return Map.of();
        }

        Set<UUID> orderIds = orders.stream()
                .map(Order::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Set<String> orderIdStrings = orderIds.stream()
                .map(UUID::toString)
                .collect(Collectors.toSet());

        List<Customer> linkedCustomers = orderIdStrings.isEmpty() ? List.of()
                : customerRepository.findByClientIdAndOrderIds(clientId, orderIdStrings);

        Set<UUID> directCustomerIds = orders.stream()
                .map(Order::getCustomerId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        List<Customer> directCustomers = directCustomerIds.isEmpty() ? List.of()
                : customerRepository.findByIdInAndClientId(directCustomerIds, clientId);

        Map<UUID, Set<Customer>> orderToCustomers = new HashMap<>();

        for (Customer customer : linkedCustomers) {
            if (customer.getOrderLinks() != null) {
                for (com.restaurant.pos.purchasing.domain.Customer.OrderLink link : customer.getOrderLinks()) {
                    if (link != null && link.getOrderId() != null && orderIds.contains(link.getOrderId())) {
                        orderToCustomers.computeIfAbsent(link.getOrderId(), k -> new LinkedHashSet<>()).add(customer);
                    }
                }
            }
        }

        Map<UUID, Customer> directCustomerMap = directCustomers.stream()
                .collect(Collectors.toMap(Customer::getId, c -> c, (a, b) -> a));

        for (Order order : orders) {
            if (order.getCustomerId() != null) {
                Customer directCustomer = directCustomerMap.get(order.getCustomerId());
                if (directCustomer != null) {
                    orderToCustomers.computeIfAbsent(order.getId(), k -> new LinkedHashSet<>()).add(directCustomer);
                }
            }
        }

        Map<UUID, List<Customer>> result = new HashMap<>();
        for (Order order : orders) {
            UUID orderId = order.getId();
            Set<Customer> customers = orderToCustomers.get(orderId);
            if (customers == null || customers.isEmpty()) {
                result.put(orderId, List.of());
                continue;
            }

            List<Customer> customerList = new ArrayList<>(customers);
            customerList.sort((a, b) -> {
                boolean aPrimary = isPrimaryForOrder(a, orderId);
                boolean bPrimary = isPrimaryForOrder(b, orderId);
                return Boolean.compare(!aPrimary, !bPrimary);
            });
            result.put(orderId, customerList);
        }
        return result;
    }

    private Map<UUID, List<OrderCustomerDto>> batchLinkedCustomers(Collection<Order> orders, UUID clientId) {
        Map<UUID, List<Customer>> entitiesMap = batchLinkedCustomerEntities(orders, clientId);
        Map<UUID, List<OrderCustomerDto>> result = new HashMap<>();
        for (Map.Entry<UUID, List<Customer>> entry : entitiesMap.entrySet()) {
            UUID orderId = entry.getKey();
            List<Customer> customers = entry.getValue();
            List<OrderCustomerDto> dtoList = new ArrayList<>();
            for (int i = 0; i < customers.size(); i++) {
                Customer customer = customers.get(i);
                dtoList.add(OrderCustomerDto.builder()
                        .id(customer.getId())
                        .name(customer.getName())
                        .phone(customer.getPhone())
                        .primary(isPrimaryForOrder(customer, orderId) || i == 0)
                        .build());
            }
            result.put(orderId, dtoList);
        }
        return result;
    }


    private String orderNeedle(UUID orderId, boolean primary) {
        if (primary) {
            return "[{\"orderId\":\"" + orderId + "\",\"isPrimary\":true}]";
        }
        return "[{\"orderId\":\"" + orderId + "\"}]";
    }

    private Invoice selectDisplayInvoice(List<Invoice> invoices) {
        if (invoices == null || invoices.isEmpty()) {
            return null;
        }
        return invoices.stream()
                .filter(this::isCustomerInvoice)
                .max(Comparator
                        .comparing((Invoice invoice) -> !isVoidStatus(invoice.getStatus()) && !isVoidStatus(invoice.getDocStatus()))
                        .thenComparing(this::invoiceSortDate))
                .orElse(null);
    }

    private Payment latestPayment(List<Payment> payments) {
        if (payments == null || payments.isEmpty()) {
            return null;
        }
        return payments.stream()
                .max(Comparator.comparing(this::paymentSortDate))
                .orElse(null);
    }

    private void voidSaleFinancialChain(Order order, String reason) {
        order.setOrderStatus("CANCELLED");
        order.setPaymentStatus("VOID");
        String voidDesc = "Voided via invoice: " + (reason != null ? reason : "No reason provided");
        order.setDescription(order.getDescription() != null && !order.getDescription().isBlank()
                ? order.getDescription() + "\n" + voidDesc
                : voidDesc);
        orderRepository.save(order);

        invoiceRepository.findByOrderId(order.getId()).forEach(linkedInvoice -> {
            if (!isVoidStatus(linkedInvoice.getStatus()) && !isVoidStatus(linkedInvoice.getDocStatus())) {
                accountingPostingService.reverseInvoice(linkedInvoice, "Invoice voided");
            }
            markInvoiceVoided(linkedInvoice, reason);
            invoiceRepository.save(linkedInvoice);
        });

        paymentRepository.findByOrderId(order.getId()).forEach(payment -> {
            if (isActivePayment(payment)) {
                accountingPostingService.reversePayment(payment, "Invoice voided");
            }
            payment.setDocStatus("VOIDED");
            payment.setIsactive("N");
            paymentRepository.save(payment);
        });

        accountingPostingService.reverseSaleCogs(order, "Invoice voided");

        // ── Restore inventory and reverse loyalty ───
        boolean wasStockDeducted = isSaleOrder(order) && (
                Boolean.TRUE.equals(order.getIsStockDeducted())
                || (orderService != null && orderService.hasStockDeductionLedger(order.getId()))
        );
        if (wasStockDeducted && orderService != null) {
            try {
                orderService.restoreStockForSale(order);
                order.setIsStockDeducted(false);
                orderRepository.save(order);
            } catch (Exception ex) {
                log.warn("Failed to restore stock when voiding invoice for order {}: {}", order.getId(), ex.getMessage());
            }
        }
        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new com.restaurant.pos.loyalty.event.LoyaltyOrderCancelledEvent(this, order));
            } catch (Exception ex) {
                log.warn("Failed to publish LoyaltyOrderCancelledEvent when voiding invoice for order {}: {}", order.getId(), ex.getMessage());
            }
        }
    }

    private void markInvoiceVoided(Invoice invoice, String reason) {
        invoice.setStatus("VOID");
        invoice.setDocStatus("VOIDED");
        invoice.setIsPaid(false);
        invoice.setAmountDue(BigDecimal.ZERO);
        if (reason != null && !reason.isBlank()) {
            invoice.setDescription("void: " + reason + (invoice.getDescription() != null ? " | " + invoice.getDescription() : ""));
        }
    }

    private boolean isSaleOrder(Order order) {
        return order != null && (order.getOrderType() == null || order.getOrderType() == OrderType.SALE);
    }

    private boolean matchesSalesInvoiceFilter(SalesInvoiceReportDto row, String filterType) {
        String ft = filterType != null ? filterType.toUpperCase(Locale.ROOT) : "ALL";
        boolean isVoided = isVoidStatus(row.getInvoiceStatus()) || isVoidStatus(row.getInvoiceDocStatus()) || isVoidStatus(row.getOrderStatus());
        BigDecimal due = row.getAmountDue();
        boolean hasDue = due != null && due.compareTo(BigDecimal.ZERO) > 0;
        boolean invoicePaid = "PAID".equalsIgnoreCase(row.getInvoiceStatus()) && !hasDue;
        boolean orderPaid = "PAID".equalsIgnoreCase(row.getPaymentStatus());
        boolean invoiceCredit = "UNPAID".equalsIgnoreCase(row.getInvoiceStatus())
                || "PARTIAL".equalsIgnoreCase(row.getInvoiceStatus())
                || hasDue;
        boolean orderCredit = row.getInvoiceId() == null
                && ("PENDING".equalsIgnoreCase(row.getPaymentStatus()) || "PARTIAL".equalsIgnoreCase(row.getPaymentStatus()));

        if ("PAID".equals(ft)) {
            return !isVoided && (invoicePaid || orderPaid);
        }
        if ("CREDIT".equals(ft)) {
            return !isVoided && (invoiceCredit || orderCredit);
        }
        if ("VOIDED".equals(ft)) {
            return isVoided;
        }
        return !isVoided;
    }

    private boolean isCustomerInvoice(Invoice invoice) {
        return invoice != null && invoice.getInvoiceType() == InvoiceType.CUSTOMER_INVOICE;
    }

    private boolean isVoidStatus(String status) {
        return status != null && ("VOID".equalsIgnoreCase(status) || "VOIDED".equalsIgnoreCase(status));
    }

    private LocalDateTime invoiceSortDate(Invoice invoice) {
        return firstDate(invoice.getInvoiceDate(), invoice.getCreatedAt(), LocalDateTime.MIN);
    }

    private LocalDateTime paymentSortDate(Payment payment) {
        return firstDate(payment.getPaymentDate(), payment.getCreatedAt(), LocalDateTime.MIN);
    }

    private LocalDateTime firstDate(LocalDateTime... dates) {
        for (LocalDateTime date : dates) {
            if (date != null) {
                return date;
            }
        }
        return null;
    }

    private List<Invoice> fetchCustomerInvoices(Instant from, Instant to, UUID orgId, UUID terminalId) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);
        ZoneId zoneId = timezoneResolver.resolveTimezone(clientId, resolvedOrgId);
        LocalDateTime ldFrom = from != null ? LocalDateTime.ofInstant(from, zoneId) : null;
        LocalDateTime ldTo = to != null ? LocalDateTime.ofInstant(to, zoneId) : null;

        return invoiceRepository.findAll((root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("clientId"), clientId));
            if (resolvedOrgId != null) {
                predicates.add(cb.equal(root.get("orgId"), resolvedOrgId));
            }
            if (terminalId != null) {
                predicates.add(cb.equal(root.get("terminalId"), terminalId));
            }
            predicates.add(cb.equal(root.get("invoiceType"), InvoiceType.CUSTOMER_INVOICE));
            if (ldFrom != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("invoiceDate"), ldFrom));
            }
            if (ldTo != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("invoiceDate"), ldTo));
            }
            query.orderBy(cb.desc(root.get("invoiceDate")));
            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        });
    }

    private List<Order> fetchSaleOrders(Instant from, Instant to, UUID orgId, UUID terminalId) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);

        return orderRepository.findAll((root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("clientId"), clientId));
            if (resolvedOrgId != null) {
                predicates.add(cb.equal(root.get("orgId"), resolvedOrgId));
            }
            if (terminalId != null) {
                predicates.add(cb.equal(root.get("terminalId"), terminalId));
            }
            predicates.add(cb.equal(root.get("orderType"), OrderType.SALE));
            predicates.add(cb.equal(root.get("orderStatus"), "COMPLETED"));
            predicates.add(cb.equal(root.get("isactive"), "Y"));
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("orderDate"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("orderDate"), to));
            }
            if (Long.class != query.getResultType() && long.class != query.getResultType()) {
                root.fetch("lines", jakarta.persistence.criteria.JoinType.LEFT);
                query.distinct(true);
            }
            query.orderBy(cb.desc(root.get("orderDate")));
            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        });
    }

    /**
     * Lightweight version that does NOT fetch order lines — used by reports that only need
     * order-level aggregation (e.g., payment breakdown, payment balances).
     */
    private List<Order> fetchSaleOrdersLightweight(Instant from, Instant to, UUID orgId, UUID terminalId) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);

        return orderRepository.findAll((root, query, cb) -> {
            var predicates = new ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("clientId"), clientId));
            if (resolvedOrgId != null) {
                predicates.add(cb.equal(root.get("orgId"), resolvedOrgId));
            }
            if (terminalId != null) {
                predicates.add(cb.equal(root.get("terminalId"), terminalId));
            }
            predicates.add(cb.equal(root.get("orderType"), OrderType.SALE));
            predicates.add(cb.equal(root.get("orderStatus"), "COMPLETED"));
            predicates.add(cb.equal(root.get("isactive"), "Y"));
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("orderDate"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("orderDate"), to));
            }
            query.orderBy(cb.desc(root.get("orderDate")));
            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        });
    }

    private UUID resolveReportOrgId(UUID requestedOrgId) {
        UUID selectedOrgId = TenantContext.getCurrentOrg();
        if (selectedOrgId != null) {
            if (requestedOrgId != null && !selectedOrgId.equals(requestedOrgId)) {
                throw new com.restaurant.pos.common.exception.BusinessException("The requested branch does not match the active branch.");
            }
            return selectedOrgId;
        }
        if (SecurityUtils.isSuperAdmin() && requestedOrgId != null) {
            throw new com.restaurant.pos.common.exception.BusinessException("The requested branch does not match the active branch.");
        }
        // Super admin with the global "All branches" selection reads every branch of their client
        return null;
    }

    private UUID reportOrgId() {
        return TenantContext.getCurrentOrg();
    }

    private boolean isActivePayment(Payment payment) {
        return payment != null
                && !"N".equalsIgnoreCase(payment.getIsactive())
                && !isVoidStatus(payment.getDocStatus());
    }

    private void addPaymentBreakdownBucket(Map<String, BigDecimal[]> payMethodMap, String paymentMethod, BigDecimal amount) {
        BigDecimal value = safe(amount);
        if (value.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        String method = normalizeReportPaymentMethod(paymentMethod);
        payMethodMap.computeIfAbsent(method, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
        payMethodMap.get(method)[0] = payMethodMap.get(method)[0].add(BigDecimal.ONE);
        payMethodMap.get(method)[1] = payMethodMap.get(method)[1].add(value);
    }

    private String normalizeReportPaymentMethod(String paymentMethod) {
        if (paymentMethod == null || paymentMethod.isBlank()) {
            return "UNASSIGNED";
        }
        return paymentMethod.trim().toUpperCase(Locale.ROOT);
    }

    private BigDecimal safe(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    /**
     * Line-level India GST sales register (outward supplies) for GSTR-1 filing.
     * Completed sales only (void/cancelled excluded by {@link #fetchSaleOrders}).
     */
    public List<com.restaurant.pos.order.dto.report.SalesGstRegisterRowDto> getSalesGstRegister(
            Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrders(from, to, orgId, terminalId);
        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);
        int dp = currencyScale.decimalPlaces(clientId, resolvedOrgId);

        Map<UUID, List<Customer>> customers = batchLinkedCustomerEntities(orders, clientId);

        Set<UUID> productIds = new HashSet<>();
        Set<UUID> orgIds = new HashSet<>();
        for (Order o : orders) {
            if (o.getOrgId() != null) orgIds.add(o.getOrgId());
            if (o.getLines() != null) {
                o.getLines().forEach(l -> { if (l.getProductId() != null) productIds.add(l.getProductId()); });
            }
        }
        Map<UUID, com.restaurant.pos.product.domain.Product> products = new HashMap<>();
        productRepository.findAllById(productIds).forEach(p -> {
            if (clientId == null || clientId.equals(p.getClientId())) products.put(p.getId(), p);
        });
        Map<UUID, com.restaurant.pos.client.domain.Organization> orgs = new HashMap<>();
        organizationRepository.findAllById(orgIds).forEach(org -> {
            if (clientId == null || clientId.equals(org.getClientId())) orgs.put(org.getId(), org);
        });

        String clientGstin = clientId == null ? null : clientRepository.findById(clientId)
                .map(com.restaurant.pos.client.domain.Client::getGstNumber).orElse(null);
        return com.restaurant.pos.order.gst.SalesGstRegisterBuilder.build(orders, customers, products, orgs, clientGstin, dp);
    }

    public TaxReportDetailsDto getTaxReportDetails(Instant from, Instant to, UUID orgId, UUID terminalId) {
        List<Order> orders = fetchSaleOrders(from, to, orgId, terminalId);

        UUID clientId = TenantContext.getCurrentTenant();
        UUID resolvedOrgId = resolveReportOrgId(orgId);
        int dp = currencyScale.decimalPlaces(clientId, resolvedOrgId);
        ZoneId zoneId = timezoneResolver.resolveTimezone(clientId, resolvedOrgId);

        Map<UUID, List<Customer>> customerEntitiesMap = batchLinkedCustomerEntities(orders, clientId);

        // 1. Group lines by tax rate for HSN summary
        Map<BigDecimal, BigDecimal[]> hsnMap = new TreeMap<>();
        // Key: taxRate. Values: [taxableAmount, cgst, sgst, totalQuantity]
        
        // 2. B2B Invoices list
        List<TaxReportDetailsDto.B2BInvoiceRow> b2bList = new ArrayList<>();
        
        // 3. B2C Summary - Group by tax rate
        Map<BigDecimal, BigDecimal[]> b2cMap = new TreeMap<>();
        // Key: taxRate. Values: [taxableAmount, cgst, sgst]

        // 4. Monthly Aggregation
        Map<String, BigDecimal[]> monthlyMap = new TreeMap<>(); // Key: "MMM yyyy"
        // Values: [taxableAmount, cgst, sgst]

        for (Order o : orders) {
            Instant od = o.getOrderDate();
            if (od == null) {
                od = o.getCreatedAt() != null ? o.getCreatedAt().atZone(zoneId).toInstant() : Instant.now();
            }
            LocalDateTime ldt = LocalDateTime.ofInstant(od, zoneId);
            String monthKey = ldt.format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy"));
            String invoiceDateStr = ldt.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd"));

            // Check if order has a linked B2B customer (customer with GST number)
            List<Customer> customers = customerEntitiesMap.getOrDefault(o.getId(), List.of());
            Customer b2bCustomer = null;
            for (Customer cust : customers) {
                if (cust.getGstNumber() != null && !cust.getGstNumber().isBlank()) {
                    b2bCustomer = cust;
                    break;
                }
            }

            boolean isB2B = b2bCustomer != null;

            if (o.getLines() != null) {
                for (OrderLine line : o.getLines()) {
                    if (!line.isActive()) continue;

                    BigDecimal rate = safe(line.getTaxRate());
                    BigDecimal qty = safe(line.getQuantity());
                    BigDecimal lineTotal = safe(line.getLineTotal());
                    BigDecimal tax = safe(line.getTaxAmount());
                    BigDecimal taxable = lineTotal.subtract(tax);
                    BigDecimal halfTax = tax.divide(BigDecimal.valueOf(2), dp, RoundingMode.HALF_UP);

                    // 1. Accumulate for HSN summary
                    hsnMap.computeIfAbsent(rate, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
                    BigDecimal[] hsnVals = hsnMap.get(rate);
                    hsnVals[0] = hsnVals[0].add(taxable);
                    hsnVals[1] = hsnVals[1].add(halfTax); // cgst
                    hsnVals[2] = hsnVals[2].add(halfTax); // sgst
                    hsnVals[3] = hsnVals[3].add(qty);

                    // 2. Accumulate for B2B or B2C
                    if (isB2B) {
                        b2bList.add(TaxReportDetailsDto.B2BInvoiceRow.builder()
                                .taxId(b2bCustomer.getGstNumber())
                                .receiverName(b2bCustomer.getName())
                                .invoiceNo(o.getInvoiceNo() != null ? o.getInvoiceNo() : o.getOrderNo())
                                .invoiceDate(invoiceDateStr)
                                .invoiceValue(safe(o.getGrandTotal()))
                                .placeOfSupply(getPlaceOfSupply(b2bCustomer.getGstNumber()))
                                .reverseCharge("N")
                                .invoiceType("Regular")
                                .taxRate(rate)
                                .taxableValue(taxable)
                                .cgst(halfTax)
                                .sgst(halfTax)
                                .igst(BigDecimal.ZERO)
                                .build());
                    } else {
                        b2cMap.computeIfAbsent(rate, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
                        BigDecimal[] b2cVals = b2cMap.get(rate);
                        b2cVals[0] = b2cVals[0].add(taxable);
                        b2cVals[1] = b2cVals[1].add(halfTax); // cgst
                        b2cVals[2] = b2cVals[2].add(halfTax); // sgst
                    }

                    // 3. Accumulate for monthly aggregation
                    monthlyMap.computeIfAbsent(monthKey, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
                    BigDecimal[] monVals = monthlyMap.get(monthKey);
                    monVals[0] = monVals[0].add(taxable);
                    monVals[1] = monVals[1].add(halfTax); // cgst
                    monVals[2] = monVals[2].add(halfTax); // sgst
                }
            }
        }

        // Build TaxCodeSummaryRow list
        List<TaxReportDetailsDto.TaxCodeSummaryRow> hsnRows = new ArrayList<>();
        for (Map.Entry<BigDecimal, BigDecimal[]> entry : hsnMap.entrySet()) {
            BigDecimal rate = entry.getKey();
            BigDecimal[] vals = entry.getValue();
            
            // Map common rate to common Indian HSN codes
            String hsnCode = "9963"; // default Restaurant Services
            String desc = "Restaurant Services";
            if (rate.compareTo(BigDecimal.valueOf(18)) == 0) {
                hsnCode = "2202";
                desc = "Beverages";
            } else if (rate.compareTo(BigDecimal.valueOf(12)) == 0) {
                hsnCode = "2106";
                desc = "Food Preparations";
            } else if (rate.compareTo(BigDecimal.valueOf(5)) == 0) {
                hsnCode = "9963";
                desc = "Restaurant Services";
            }

            hsnRows.add(TaxReportDetailsDto.TaxCodeSummaryRow.builder()
                    .taxCode(hsnCode)
                    .description(desc)
                    .uqc("OTH")
                    .totalQuantity(vals[3])
                    .taxableValue(vals[0])
                    .centralTax(vals[1])
                    .stateTax(vals[2])
                    .integratedTax(BigDecimal.ZERO)
                    .cessAmount(BigDecimal.ZERO)
                    .taxRate(rate)
                    .build());
        }

        // Build B2CSummaryRow list
        List<TaxReportDetailsDto.B2CSummaryRow> b2cList = new ArrayList<>();
        for (Map.Entry<BigDecimal, BigDecimal[]> entry : b2cMap.entrySet()) {
            b2cList.add(TaxReportDetailsDto.B2CSummaryRow.builder()
                    .type("B2C (Others)")
                    .placeOfSupply("State")
                    .taxRate(entry.getKey())
                    .taxableValue(entry.getValue()[0])
                    .cgst(entry.getValue()[1])
                    .sgst(entry.getValue()[2])
                    .igst(BigDecimal.ZERO)
                    .build());
        }

        // Build MonthlyAggregationRow list
        List<TaxReportDetailsDto.MonthlyAggregationRow> monthlyList = new ArrayList<>();
        for (Map.Entry<String, BigDecimal[]> entry : monthlyMap.entrySet()) {
            monthlyList.add(TaxReportDetailsDto.MonthlyAggregationRow.builder()
                    .period(entry.getKey())
                    .taxableValue(entry.getValue()[0])
                    .cgst(entry.getValue()[1])
                    .sgst(entry.getValue()[2])
                    .igst(BigDecimal.ZERO)
                    .build());
        }

        return TaxReportDetailsDto.builder()
                .taxCodeSummary(hsnRows)
                .b2bInvoices(b2bList)
                .b2cSummary(b2cList)
                .monthlyAggregation(monthlyList)
                .build();
    }

    private String getPlaceOfSupply(String gstin) {
        if (gstin == null || gstin.length() < 2) return "State";
        String code = gstin.substring(0, 2);
        switch (code) {
            case "27": return "27-Maharashtra";
            case "29": return "29-Karnataka";
            case "33": return "33-Tamil Nadu";
            case "07": return "07-Delhi";
            case "09": return "09-Uttar Pradesh";
            case "19": return "19-West Bengal";
            case "36": return "36-Telangana";
            case "37": return "37-Andhra Pradesh";
            case "24": return "24-Gujarat";
            case "03": return "03-Punjab";
            case "06": return "06-Haryana";
            case "08": return "08-Rajasthan";
            default: return code + "-State";
        }
    }
}

