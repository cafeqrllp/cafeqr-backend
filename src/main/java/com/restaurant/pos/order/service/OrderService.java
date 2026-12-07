package com.restaurant.pos.order.service;

import com.restaurant.pos.accounting.domain.PaymentAllocation;
import com.restaurant.pos.accounting.repository.PaymentAllocationRepository;
import com.restaurant.pos.order.dto.OrderPaymentDto;
import com.fasterxml.jackson.databind.JsonNode;
import com.restaurant.pos.loyalty.event.LoyaltyOrderCancelledEvent;
import com.restaurant.pos.loyalty.event.LoyaltyOrderSettledEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.accounting.service.AccountingPostingService;
import com.restaurant.pos.common.dto.ConfigurationDto;
import com.restaurant.pos.common.exception.ResourceNotFoundException;
import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.service.BranchContextService;
import com.restaurant.pos.common.service.CurrencyScaleService;
import com.restaurant.pos.common.service.SystemConfigurationService;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.common.util.SecurityUtils;
import com.restaurant.pos.credit.domain.CreditCustomer;
import com.restaurant.pos.credit.repository.CreditCustomerRepository;
import com.restaurant.pos.inventory.service.InventoryService;
import com.restaurant.pos.invoice.domain.Invoice;
import com.restaurant.pos.invoice.domain.InvoiceType;
import com.restaurant.pos.invoice.domain.InvoiceLine;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.domain.OrderStatus;
import com.restaurant.pos.order.domain.PaymentStatus;
import com.restaurant.pos.order.domain.Payment;
import com.restaurant.pos.order.domain.PaymentSplit;
import com.restaurant.pos.order.domain.PaymentType;
import com.restaurant.pos.order.domain.DiscountEngineVersion;
import com.restaurant.pos.order.dto.OrderCancelRequest;
import com.restaurant.pos.order.dto.OrderCreditCompletionRequest;
import com.restaurant.pos.order.dto.OrderCustomerDto;
import com.restaurant.pos.order.dto.CalculationRequest;
import com.restaurant.pos.order.dto.CalculationLineRequest;
import com.restaurant.pos.order.dto.CalculatedLine;
import com.restaurant.pos.order.dto.CalculationResult;
import com.restaurant.pos.order.dto.OrderLineSummaryDto;
import com.restaurant.pos.order.dto.OrderAddTableRequest;
import com.restaurant.pos.order.dto.OrderDtoMapper;
import com.restaurant.pos.order.dto.OrderMoveTableRequest;
import com.restaurant.pos.order.dto.OrderSettleRequest;
import com.restaurant.pos.order.dto.OrderSummaryDto;
import com.restaurant.pos.loyalty.command.LoyaltyCommandService;
import com.restaurant.pos.invoice.repository.InvoiceRepository;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.order.repository.PaymentRepository;
import com.restaurant.pos.order.repository.PaymentSplitRepository;
import com.restaurant.pos.print.domain.PrintJobKind;
import com.restaurant.pos.print.service.PrintJobService;
import com.restaurant.pos.push.service.PushNotificationService;
import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.repository.ProductRepository;
import com.restaurant.pos.common.context.TimezoneResolver;
import com.restaurant.pos.sequence.domain.DocumentType;
import com.restaurant.pos.sequence.service.DocumentSequenceService;
import com.restaurant.pos.sequence.service.OfflineSequenceLeaseService;
import com.restaurant.pos.table.domain.RestaurantTable;
import com.restaurant.pos.table.repository.RestaurantTableRepository;
import com.restaurant.pos.purchasing.domain.Customer;
import com.restaurant.pos.purchasing.repository.CustomerRepository;
import com.restaurant.pos.purchasing.repository.CurrencyRepository;
import com.restaurant.pos.print.service.PrintConfigurationService;
import com.restaurant.pos.whatsapp.service.WhatsAppService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@SuppressWarnings("null")
public class OrderService {
    /** Statuses that are no longer running orders. MERGED: its items now live on the target order. */
    private static final List<String> CLOSED_SALE_STATUSES = List.of("COMPLETED", "PAID", "CANCELLED", "VOID", "MERGED");
    private static final int DEFAULT_HISTORY_PAGE_SIZE = 20;
    private static final int MAX_HISTORY_PAGE_SIZE = 5000;
    private static final int MAX_SYNC_ORDER_CHANGES = 200;
    private static final Duration DEFAULT_HISTORY_WINDOW = Duration.ofDays(1);
    private static final Duration MAX_HISTORY_WINDOW = Duration.ofDays(31);
    @SuppressWarnings("unused")
    private static final List<String> PAYMENT_METHODS = List.of("CASH", "ONLINE", "UPI", "CARD", "BANK", "CHEQUE",
            "MIXED");
    @SuppressWarnings("unused")
    private static final List<String> PAYMENT_SPLIT_METHODS = List.of("CASH", "ONLINE", "UPI", "CARD", "BANK",
            "CHEQUE");

    private static final Map<String, Set<String>> ALLOWED_OPERATIONAL_TRANSITIONS = Map.of(
            "DRAFT", Set.of("CONFIRMED", "CANCELLED"),
            "CONFIRMED", Set.of("IN_PROGRESS", "READY", "CANCELLED"),
            "IN_PROGRESS", Set.of("READY", "CONFIRMED", "CANCELLED"),
            "READY", Set.of("CONFIRMED", "IN_PROGRESS", "CANCELLED"),
            "PENDING", Set.of("CONFIRMED", "CANCELLED"));

    private static final Set<String> FINANCIAL_STATUS_NAMES = Set.of(
            "BILLED", "COMPLETED", "VOID", "MERGED");

    private final OrderRepository orderRepository;
    private final InvoiceRepository invoiceRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentSplitRepository paymentSplitRepository;
    private final PaymentAllocationRepository paymentAllocationRepository;
    private final AccountingPostingService accountingPostingService;
    private final InventoryService inventoryService;
    private final com.restaurant.pos.inventory.repository.StockLedgerRepository stockLedgerRepository;
    private final RestaurantTableRepository tableRepository;
    private final DocumentSequenceService sequenceService;
    private final OfflineSequenceLeaseService offlineSequenceLeaseService;
    private final PrintJobService printJobService;
    private final PrintConfigurationService printConfigurationService;
    private final ProductRepository productRepository;
    private final CustomerRepository customerRepository;
    private final CreditCustomerRepository creditCustomerRepository;
    private final SystemConfigurationService configurationService;
    private final ObjectMapper objectMapper;
    private final BranchContextService branchContext;
    private final com.restaurant.pos.auth.repository.UserRepository userRepository;
    private final PushNotificationService pushNotificationService;
    private final TimezoneResolver timezoneResolver;
    private final CurrencyRepository currencyRepository;
    private final CurrencyScaleService currencyScale;
    private final OrderCalculationService orderCalculationService;
    private final LoyaltyCommandService loyaltyCommandService;
    private final org.springframework.context.ApplicationContext applicationContext;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final OrderTableService orderTableService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private WhatsAppService whatsAppService;

    /**
     * Per-thread user display name cache. Each request thread gets its own map so
     * that
     * concurrent requests never interfere with each other's cache warm/clear
     * lifecycle.
     * Populated in bulk by {@link #warmUserNameCache} and cleared in a finally
     * block
     * after the batch mapping completes.
     */
    private final ThreadLocal<Map<String, String>> userNameCache = ThreadLocal.withInitial(java.util.HashMap::new);

    void recalculateOrderTotals(Order order) {
        if (order == null)
            return;

        boolean hasValidLines = false;
        if (order.getLines() != null) {
            hasValidLines = order.getLines().stream()
                    .filter(line -> "Y".equalsIgnoreCase(line.getIsactive()))
                    .anyMatch(line -> line.getUnitPrice() != null || line.getProductId() != null);
        }
        if (!hasValidLines) {
            BigDecimal currentTotal = BigDecimal.ZERO;
            if (order.getLines() != null) {
                currentTotal = order.getLines().stream()
                        .filter(OrderLine::isActive)
                        .map(l -> l.getLineTotal() != null ? l.getLineTotal() : BigDecimal.ZERO)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
            }
            if (currentTotal.compareTo(BigDecimal.ZERO) <= 0) {
                currentTotal = order.getTotalAmount() != null && order.getTotalAmount().compareTo(BigDecimal.ZERO) > 0
                        ? order.getTotalAmount()
                        : (order.getGrandTotal() != null ? preRoundOffTotal(order) : BigDecimal.ZERO);
            }

            BigDecimal disc = BigDecimal.ZERO;
            if (order.getOrderDiscountValue() != null) {
                if ("PERCENT".equalsIgnoreCase(order.getOrderDiscountType())) {
                    disc = currentTotal.multiply(
                            order.getOrderDiscountValue().divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP));
                } else {
                    disc = order.getOrderDiscountValue();
                }
            }
            order.setTotalDiscountAmount(disc.setScale(moneyScale(order), RoundingMode.HALF_UP));

            boolean hasRoundOff = order.getRoundOffAmount() != null && order.getRoundOffAmount().compareTo(BigDecimal.ZERO) != 0;
            if (order.getDiscountSource() == com.restaurant.pos.order.domain.DiscountSource.MANUAL || order.getLoyaltyAmount() != null || hasRoundOff) {
                BigDecimal roundOff = order.getRoundOffAmount() != null ? order.getRoundOffAmount() : BigDecimal.ZERO;
                BigDecimal loyaltyAmt = order.getLoyaltyAmount() != null ? order.getLoyaltyAmount() : BigDecimal.ZERO;
                BigDecimal finalPayable = currentTotal.subtract(disc).subtract(loyaltyAmt).add(roundOff).max(BigDecimal.ZERO);
                order.setGrandTotal(finalPayable.setScale(moneyScale(order), RoundingMode.HALF_UP));
            }
            return;
        }

        ConfigurationDto config = configurationService.getEffectiveConfigurationForBranch(order.getOrgId());

        List<CalculationLineRequest> lineRequests = new ArrayList<>();
        if (order.getLines() != null) {
            for (OrderLine line : order.getLines()) {
                if (!"Y".equalsIgnoreCase(line.getIsactive()))
                    continue;
                CalculationLineRequest req = CalculationLineRequest.builder()
                        .lineId(line.getId())
                        .clientLineId(line.getClientLineId())
                        .productId(line.getProductId())
                        .variantId(line.getVariantId())
                        .productName(line.getProductName())
                        .categoryName(line.getCategoryName())
                        .isPackagedGood(line.getIsPackagedGood())
                        .quantity(line.getQuantity())
                        .unitPrice(line.getUnitPrice())
                        .taxRate(line.getTaxRate())
                        .taxType(line.getTaxType() != null ? line.getTaxType().name() : null)
                        .taxCode(line.getTaxCode())
                        .taxName(line.getTaxName())
                        .lineDiscountType(resolveLineDiscountType(line))
                        .lineDiscountValue(resolveLineDiscountValue(line))
                        .discountAmount(line.getManualDiscountAmount())
                        .discountPercent(line.getManualDiscountPercent())
                        .build();
                lineRequests.add(req);
            }
        }

        boolean isCreditOrder = order.getCreditCustomerId() != null
                || "CREDIT".equalsIgnoreCase(order.getReference())
                || "CREDIT".equalsIgnoreCase(order.getPaymentMethod());

        CalculationRequest request = CalculationRequest.builder()
                .lines(lineRequests)
                .orderDiscountType(order.getOrderDiscountType())
                .orderDiscountValue(order.getOrderDiscountValue())
                .requestedRoundOff(isCreditOrder ? BigDecimal.ZERO : order.getRoundOffAmount())
                .roundOffMode(isCreditOrder ? "DISABLED" : order.getRoundOffMode())
                .orgId(order.getOrgId())
                .build();

        CalculationResult result = orderCalculationService.calculate(request, config);

        order.setGrossAmount(result.getGrossAmount());
        order.setTotalDiscountAmount(result.getLineDiscountDisplayAmount().add(result.getOrderDiscountDisplayAmount()));
        order.setTotalTaxAmount(result.getTotalTax());
        order.setTotalAmount(result.getTotalBeforeRoundOff());

        BigDecimal calcGrandTotal = result.getGrandTotal();
        if (order.getLoyaltyAmount() != null && order.getLoyaltyAmount().compareTo(BigDecimal.ZERO) > 0) {
            calcGrandTotal = calcGrandTotal.subtract(order.getLoyaltyAmount()).max(BigDecimal.ZERO);
        }
        order.setGrandTotal(calcGrandTotal);
        order.setRoundOffAmount(result.getRoundOffAmount());

        // Map transient fields for discount breakdown face/base
        order.setLineDiscountFaceAmount(result.getLineDiscountDisplayAmount());
        order.setLineDiscountBaseAmount(result.getTotalLineDiscountBase());
        order.setOrderDiscountFaceAmount(result.getOrderDiscountDisplayAmount());
        order.setOrderDiscountBaseAmount(result.getTotalOrderDiscountBase());

        // Stamp the authoritative calculation version from result so Order and Invoice
        // are always in sync
        order.setDiscountCalculationVersion(result.getEngineVersion());

        java.util.Map<UUID, CalculatedLine> byLineId = result.getLines().stream()
                .filter(cl -> cl.getLineId() != null)
                .collect(Collectors.toMap(CalculatedLine::getLineId, cl -> cl));
        java.util.Map<UUID, CalculatedLine> byClientLineId = result.getLines().stream()
                .filter(cl -> cl.getClientLineId() != null)
                .collect(Collectors.toMap(CalculatedLine::getClientLineId, cl -> cl));

        if (order.getLines() != null) {
            for (OrderLine line : order.getLines()) {
                if (!"Y".equalsIgnoreCase(line.getIsactive()))
                    continue;

                CalculatedLine cl = null;
                // Prefer stable clientLineId, fall back to persisted lineId — never positional
                // index
                if (line.getClientLineId() != null) {
                    cl = byClientLineId.get(line.getClientLineId());
                }
                if (cl == null && line.getId() != null) {
                    cl = byLineId.get(line.getId());
                }
                if (cl == null) {
                    throw new IllegalStateException(
                            "Financial integrity error: calculation result missing for active order line" +
                                    " [lineId=" + line.getId() + ", clientLineId=" + line.getClientLineId() + "]." +
                                    " This indicates a line identity mismatch. Aborting save.");
                }

                line.setGrossLineAmount(cl.getGrossFaceAmount());
                line.setUnitPriceExTax(cl.getUnitPriceExTax());
                line.setTaxableAmount(cl.getTaxableAmount());
                line.setTaxType(cl.getTaxType());
                line.setTaxRate(cl.getTaxRate());
                line.setTaxSnapshotRate(cl.getTaxRate());
                line.setTaxAmount(cl.getTaxAmount());
                line.setLineTotal(cl.getLineTotal());

                if ("PERCENT".equalsIgnoreCase(cl.getLineDiscountInputType())) {
                    line.setManualDiscountPercent(cl.getLineDiscountInputValue());
                    line.setManualDiscountAmount(null);
                } else if ("AMOUNT".equalsIgnoreCase(cl.getLineDiscountInputType())) {
                    line.setManualDiscountAmount(cl.getLineDiscountInputValue());
                    line.setManualDiscountPercent(null);
                } else {
                    line.setManualDiscountAmount(null);
                    line.setManualDiscountPercent(null);
                }
                line.setDiscountAmount(cl.getLineDiscountFaceAmount().add(cl.getAllocatedOrderDiscountFace()));
                line.setAllocatedOrderDiscount(cl.getAllocatedOrderDiscountBase());
            }
        }
    }

    private String resolveLineDiscountType(OrderLine line) {
        if (line.getManualDiscountPercent() != null
                && line.getManualDiscountPercent().compareTo(BigDecimal.ZERO) > 0) {
            return "PERCENT";
        }
        if (line.getManualDiscountAmount() != null
                && line.getManualDiscountAmount().compareTo(BigDecimal.ZERO) > 0) {
            return "AMOUNT";
        }
        return null;
    }

    private BigDecimal resolveLineDiscountValue(OrderLine line) {
        if (line.getManualDiscountPercent() != null
                && line.getManualDiscountPercent().compareTo(BigDecimal.ZERO) > 0) {
            return line.getManualDiscountPercent();
        }
        if (line.getManualDiscountAmount() != null
                && line.getManualDiscountAmount().compareTo(BigDecimal.ZERO) > 0) {
            return line.getManualDiscountAmount();
        }
        return null;
    }

    private void prepareSourceFields(Order order) {
        UUID terminalId = TenantContext.getCurrentTerminal();
        if (order.getTerminalId() == null) {
            order.setTerminalId(terminalId);
        }
        if (order.getSourceTerminalId() == null) {
            order.setSourceTerminalId(order.getTerminalId() != null ? order.getTerminalId() : terminalId);
        }
        if (order.getSyncOrigin() == null || order.getSyncOrigin().isBlank()) {
            order.setSyncOrigin(order.getSourceOperationId() == null ? "CLOUD_ONLINE" : "OFFLINE_QUEUE");
        }
        if (order.getOrderDate() == null) {
            if (order.getOfflineCreatedAt() != null) {
                ZoneId zoneId = timezoneResolver.resolveTimezone(order.getClientId(), order.getOrgId());
                order.setOrderDate(order.getOfflineCreatedAt().atZone(zoneId).toInstant());
            } else {
                order.setOrderDate(Instant.now());
            }
        }
        if (order.getCurrencyId() == null) {
            UUID orgId = order.getOrgId();
            if (orgId == null) {
                orgId = resolveOrderWriteOrgId(order);
            }
            UUID clientId = order.getClientId() != null ? order.getClientId() : TenantContext.getCurrentTenant();
            if (clientId != null) {
                if (orgId != null) {
                    currencyRepository.findByClientIdAndOrgIdAndIsDefaultTrue(clientId, orgId)
                            .stream().findFirst()
                            .ifPresentOrElse(
                                    c -> order.setCurrencyId(c.getId()),
                                    () -> currencyRepository.findByClientIdAndIsDefaultTrue(clientId)
                                            .stream().findFirst().ifPresent(c -> order.setCurrencyId(c.getId())));
                } else {
                    currencyRepository.findByClientIdAndIsDefaultTrue(clientId)
                            .stream().findFirst().ifPresent(c -> order.setCurrencyId(c.getId()));
                }
            }
        }
    }

    private void assignOrderNumber(Order order) {
        OrderType type = order.getOrderType() == null ? OrderType.SALE : order.getOrderType();
        DocumentType docType = switch (type) {
            case PURCHASE -> DocumentType.PURCHASE_ORDER;
            case EXPENSE -> DocumentType.EXPENSE;
            default -> DocumentType.SALE_ORDER;
        };
        order.setOrderNo(resolveDocumentNumber(order, docType, order.getOrderNo()));
    }

    private String resolveDocumentNumber(Order order, DocumentType documentType, String requestedNumber) {
        if (requestedNumber != null && !requestedNumber.isBlank()) {
            boolean isTemporaryOfflineNumber = requestedNumber.startsWith("OFFLINE-");
            if (!isTemporaryOfflineNumber
                    && (isMainOfflineSync(order) || (order != null && (order.getOriginalOrderId() != null
                            || (order.getRevisionNumber() != null && order.getRevisionNumber() > 0))))) {
                if (isMainOfflineSync(order)) {
                    offlineSequenceLeaseService.consumeLeasedNumber(
                            documentType,
                            requestedNumber,
                            order.getSourceTerminalId() != null ? order.getSourceTerminalId() : order.getTerminalId());
                }
                return requestedNumber;
            }
        }
        UUID orgId = order != null ? order.getOrgId() : null;
        if (orgId == null) {
            orgId = resolveOrderWriteOrgId(order);
        }
        return sequenceService.generateNextSequence(documentType, orgId);
    }

    private boolean isMainOfflineSync(Order order) {
        return order != null && ("MAIN_OFFLINE".equalsIgnoreCase(order.getSyncOrigin())
                || "OFFLINE_QUEUE".equalsIgnoreCase(order.getSyncOrigin()));
    }

    private UUID resolveOrderWriteOrgId(Order order) {
        UUID currentOrgId = TenantContext.getCurrentOrg();
        UUID requestedOrgId = order != null ? order.getOrgId() : null;
        if (currentOrgId != null) {
            if (requestedOrgId != null && !currentOrgId.equals(requestedOrgId)) {
                throw new BusinessException("Selected branch does not match the requested order branch.");
            }
            return currentOrgId;
        }

        if (order != null && order.getTableId() != null) {
            RestaurantTable table = tableRepository
                    .findByIdAndClientId(order.getTableId(), TenantContext.getCurrentTenant())
                    .orElseThrow(() -> new ResourceNotFoundException("Target table not found"));
            if (table.getOrgId() != null) {
                if (requestedOrgId != null && !requestedOrgId.equals(table.getOrgId())) {
                    throw new BusinessException("Selected table belongs to another branch.");
                }
                return table.getOrgId();
            }
        }

        return branchContext.requireWriteOrgId(requestedOrgId);
    }

    private LocalDateTime sourceBusinessDateTime(Order order) {
        if (order != null && order.getOrderDate() != null) {
            ZoneId zoneId = timezoneResolver.resolveTimezone(order.getClientId(), order.getOrgId());
            return LocalDateTime.ofInstant(order.getOrderDate(), zoneId);
        }
        if (order != null && order.getOfflineCreatedAt() != null) {
            return order.getOfflineCreatedAt();
        }
        if (order != null && order.getCreatedAt() != null) {
            ZoneId zoneId = timezoneResolver.resolveTimezone(order.getClientId(), order.getOrgId());
            return order.getCreatedAt().atZone(java.time.ZoneOffset.UTC).withZoneSameInstant(zoneId).toLocalDateTime();
        }
        return LocalDateTime.now();
    }

    // UTC counterpart of sourceBusinessDateTime, for stored invoice/payment dates (frontend reads them as UTC).
    private LocalDateTime sourceUtcDateTime(Order order) {
        if (order != null && order.getOrderDate() != null) {
            return LocalDateTime.ofInstant(order.getOrderDate(), ZoneOffset.UTC);
        }
        if (order != null && order.getOfflineCreatedAt() != null) {
            ZoneId zoneId = timezoneResolver.resolveTimezone(order.getClientId(), order.getOrgId());
            return order.getOfflineCreatedAt().atZone(zoneId).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
        if (order != null && order.getCreatedAt() != null) {
            return order.getCreatedAt();
        }
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private boolean shouldGenerateInvoice(Order order) {
        if (order == null) {
            return false;
        }
        String status = order.getOrderStatus();
        if (order.getOrderType() == OrderType.SALE) {
            return "KITCHEN".equalsIgnoreCase(status)
                    || "CONFIRMED".equalsIgnoreCase(status)
                    || "IN_PROGRESS".equalsIgnoreCase(status)
                    || "READY".equalsIgnoreCase(status)
                    || "BILLED".equalsIgnoreCase(status)
                    || "COMPLETED".equalsIgnoreCase(status);
        }
        return "BILLED".equalsIgnoreCase(status) || "COMPLETED".equalsIgnoreCase(status);
    }

    private void enqueueCloudPrintJobs(Order order) {
        enqueueCloudPrintJobs(order, null, null);
    }

    private void enqueueCloudPrintJobs(Order order, List<OrderLine> addedLines, List<OrderLine> removedLines) {
        try {
            if (order == null || order.getOrderType() != OrderType.SALE || isMainOfflineSync(order)) {
                log.info("enqueueCloudPrintJobs skipped: order is null or not a sale, or offline sync. Order: {}",
                        order != null ? order.getId() : "null");
                return;
            }
            String status = order.getOrderStatus();
            log.info("enqueueCloudPrintJobs check: orderId={}, status={}, addedLines={}, removedLines={}",
                    order.getId(), status, (addedLines != null ? addedLines.size() : 0),
                    (removedLines != null ? removedLines.size() : 0));
            if ("KITCHEN".equalsIgnoreCase(status)
                    || "ORDERED".equalsIgnoreCase(status)
                    || "CONFIRMED".equalsIgnoreCase(status)
                    || "IN_PROGRESS".equalsIgnoreCase(status)
                    || "READY".equalsIgnoreCase(status)
                    || "PENDING".equalsIgnoreCase(status)
                    || "NEW".equalsIgnoreCase(status)
                    || "SAVED".equalsIgnoreCase(status)
                    || "OPEN".equalsIgnoreCase(status)) {
                if (shouldSkipAutoPrint(order, PrintJobKind.KOT)) {
                    log.info("Skipping backend auto KOT print job for order {} because requester will print locally",
                            order.getId());
                    return;
                }
                boolean hasAdded = addedLines != null && !addedLines.isEmpty();
                boolean hasRemoved = removedLines != null && !removedLines.isEmpty();
                if (addedLines != null || removedLines != null) {
                    if (hasAdded || hasRemoved) {
                        log.info("Calling enqueueKotEditJob for order {}", order.getId());
                        printJobService.enqueueKotEditJob(order, addedLines, removedLines, "edit");
                    } else {
                        log.info("addedLines and removedLines are both empty for order {}, no KOT edit generated",
                                order.getId());
                    }
                } else {
                    log.info("Calling enqueueForOrder (New KOT) for order {}", order.getId());
                    printJobService.enqueueForOrder(order, PrintJobKind.KOT, "auto");
                }
            } else if ("BILLED".equalsIgnoreCase(status)) {
                if (shouldSkipAutoPrint(order, PrintJobKind.BILL)) {
                    log.info(
                            "Skipping backend auto BILL print job for billed order {} because requester will print locally",
                            order.getId());
                    return;
                }
                printJobService.enqueueForOrder(order, PrintJobKind.BILL, "auto");
            } else if ("COMPLETED".equalsIgnoreCase(status)) {
                if (shouldSkipAutoPrint(order, PrintJobKind.BILL)) {
                    log.info(
                            "Skipping backend auto BILL print job for completed order {} because requester will print locally",
                            order.getId());
                    return;
                }
                printJobService.enqueueForOrder(order, PrintJobKind.BILL, "auto");
            }
        } catch (Exception ex) {
            log.warn("Unable to enqueue cloud print job for order {}", order == null ? null : order.getId(), ex);
        }
    }

    @SuppressWarnings({"unused", "unchecked"})
    private void dispatchMasterKotJobs(Order order, List<OrderLine> addedLines, List<OrderLine> removedLines) {
        try {
            UUID terminalId = order.getSourceTerminalId() != null ? order.getSourceTerminalId() : order.getTerminalId();
            if (terminalId == null) {
                terminalId = TenantContext.getCurrentTerminal();
            }
            Map<String, Object> configMap = printConfigurationService.effective(terminalId, order.getOrgId());
            if (configMap == null || !configMap.containsKey("defaults")) return;
            
            Map<String, Object> defaults = (Map<String, Object>) configMap.get("defaults");
            Object printMasterKotObj = defaults.get("printMasterKot");
            boolean isMasterEnabled = Boolean.TRUE.equals(printMasterKotObj) || "true".equals(String.valueOf(printMasterKotObj));
            
            if (isMasterEnabled) {
                Object profileIdsObj = defaults.get("masterKotProfileIds");
                if (profileIdsObj instanceof List) {
                    List<?> profileIds = (List<?>) profileIdsObj;
                    for (Object profileId : profileIds) {
                        String id = String.valueOf(profileId);
                        if (id != null && !id.isBlank()) {
                            log.info("Dispatching Master KOT to profile {} for order {}", id, order.getId());
                            if (addedLines != null || removedLines != null) {
                                printJobService.enqueueDirectedKotEditJob(order, addedLines, removedLines, "master", id);
                            } else {
                                printJobService.enqueueDirectedJob(order, PrintJobKind.KOT, "master", id);
                            }
                        }
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to dispatch Master KOT jobs for order {}", order.getId(), ex);
        }
    }

    private boolean shouldSkipAutoPrint(Order order, PrintJobKind kind) {
        if (order == null || kind == null || order.getSkipAutoPrintKinds() == null) {
            return false;
        }
        return order.getSkipAutoPrintKinds().stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .anyMatch(value -> kind.name().equalsIgnoreCase(value));
    }

    private void calculateKotDelta(Order oldOrder, Order newOrder, List<OrderLine> addedLines,
            List<OrderLine> removedLines) {
        if (oldOrder == null || newOrder == null) {
            return;
        }
        java.util.Map<String, java.math.BigDecimal> oldQtyMap = new java.util.HashMap<>();
        java.util.Map<String, OrderLine> oldLineMap = new java.util.HashMap<>();
        if (oldOrder.getLines() != null) {
            for (OrderLine line : oldOrder.getLines()) {
                if (line.getProductId() == null)
                    continue;
                String key = line.getProductId() + ":" + (line.getVariantId() != null ? line.getVariantId() : "null");
                oldQtyMap.put(key, oldQtyMap.getOrDefault(key, java.math.BigDecimal.ZERO)
                        .add(line.getQuantity() != null ? line.getQuantity() : java.math.BigDecimal.ZERO));
                oldLineMap.put(key, line);
            }
        }

        java.util.Map<String, java.math.BigDecimal> newQtyMap = new java.util.HashMap<>();
        java.util.Map<String, OrderLine> newLineMap = new java.util.HashMap<>();
        if (newOrder.getLines() != null) {
            for (OrderLine line : newOrder.getLines()) {
                if (line.getProductId() == null)
                    continue;
                String key = line.getProductId() + ":" + (line.getVariantId() != null ? line.getVariantId() : "null");
                newQtyMap.put(key, newQtyMap.getOrDefault(key, java.math.BigDecimal.ZERO)
                        .add(line.getQuantity() != null ? line.getQuantity() : java.math.BigDecimal.ZERO));
                newLineMap.put(key, line);
            }
        }

        // 1. Added or increased items
        for (java.util.Map.Entry<String, java.math.BigDecimal> entry : newQtyMap.entrySet()) {
            String key = entry.getKey();
            java.math.BigDecimal newQty = entry.getValue();
            java.math.BigDecimal oldQty = oldQtyMap.getOrDefault(key, java.math.BigDecimal.ZERO);
            if (newQty.compareTo(oldQty) > 0) {
                java.math.BigDecimal diffQty = newQty.subtract(oldQty);
                OrderLine baseLine = newLineMap.get(key);
                OrderLine copy = OrderLine.builder()
                        .productId(baseLine.getProductId())
                        .variantId(baseLine.getVariantId())
                        .productName(baseLine.getProductName())
                        .categoryName(baseLine.getCategoryName())
                        .isPackagedGood(baseLine.getIsPackagedGood())
                        .quantity(diffQty)
                        .unitOfMeasure(baseLine.getUnitOfMeasure())
                        .unitPrice(baseLine.getUnitPrice())
                        .taxRate(baseLine.getTaxRate())
                        .build();
                addedLines.add(copy);
            }
        }

        // 2. Removed or decreased items
        for (java.util.Map.Entry<String, java.math.BigDecimal> entry : oldQtyMap.entrySet()) {
            String key = entry.getKey();
            java.math.BigDecimal oldQty = entry.getValue();
            java.math.BigDecimal newQty = newQtyMap.getOrDefault(key, java.math.BigDecimal.ZERO);
            if (oldQty.compareTo(newQty) > 0) {
                java.math.BigDecimal diffQty = oldQty.subtract(newQty);
                OrderLine baseLine = oldLineMap.get(key);
                OrderLine copy = OrderLine.builder()
                        .productId(baseLine.getProductId())
                        .variantId(baseLine.getVariantId())
                        .productName(baseLine.getProductName())
                        .categoryName(baseLine.getCategoryName())
                        .isPackagedGood(baseLine.getIsPackagedGood())
                        .quantity(diffQty)
                        .unitOfMeasure(baseLine.getUnitOfMeasure())
                        .unitPrice(baseLine.getUnitPrice())
                        .taxRate(baseLine.getTaxRate())
                        .build();
                removedLines.add(copy);
            }
        }
    }

    private void validateTableAvailableForNewOrder(Order order) {
        if (order == null || order.getTableId() == null) {
            return;
        }

        OrderType orderType = order.getOrderType() == null ? OrderType.SALE : order.getOrderType();
        if (orderType != OrderType.SALE) {
            return;
        }

        // When an offline-completed dine-in order is synced from the queue, the table
        // may already be OCCUPIED (the KOT that was placed before going offline was
        // synced
        // first and set the table status). The settlement is a self-contained final
        // order
        // created offline — it must not be rejected just because the table is now
        // occupied.
        // Skip the table-available guard for any terminal offline order so it syncs
        // cleanly.
        String status = order.getOrderStatus() == null ? "" : order.getOrderStatus().toUpperCase();
        String syncOrigin = order.getSyncOrigin() == null ? "" : order.getSyncOrigin().toUpperCase();
        boolean isOfflineOrigin = syncOrigin.contains("OFFLINE");
        boolean isFinalStatus = "COMPLETED".equals(status) || "BILLED".equals(status) || "PAID".equals(status);
        if (isOfflineOrigin && isFinalStatus) {
            log.debug(
                    "[Order Create] Skipping table-available check for offline final order (syncOrigin={}, orderStatus={})",
                    order.getSyncOrigin(), order.getOrderStatus());
            return;
        }

        RestaurantTable table = getTenantTable(order.getTableId());
        if (order.getOrgId() != null && table.getOrgId() != null && !order.getOrgId().equals(table.getOrgId())) {
            throw new BusinessException("Selected table belongs to another branch.");
        }
        TableStatusRules.ensureTableAvailableForOrder(table);
    }

    private Order hydrateOrderLines(Order order) {
        if (order == null || order.getLines() == null || order.getLines().isEmpty()) {
            return order;
        }

        boolean needsHydration = order.getLines().stream()
                .anyMatch(line -> line.getProductId() != null
                        && (line.getProductName() == null || line.getProductName().isBlank()
                                || line.getCategoryName() == null || line.getCategoryName().isBlank()
                                || line.getIsPackagedGood() == null));

        if (!needsHydration) {
            return order;
        }

        List<UUID> productIds = order.getLines().stream()
                .map(OrderLine::getProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        if (productIds.isEmpty()) {
            return order;
        }

        Map<UUID, Product> productsById = productRepository.findByIdIn(productIds).stream()
                .collect(Collectors.toMap(Product::getId, product -> product));

        for (OrderLine line : order.getLines()) {
            Product product = productsById.get(line.getProductId());
            if (product == null) {
                continue;
            }

            if (order.getOrderType() == OrderType.PURCHASE) {
                if (product.getRecipeLines() != null && !product.getRecipeLines().isEmpty()) {
                    throw new BusinessException(
                            "Product '" + product.getName() + "' has ingredients and cannot be purchased directly.");
                }
            }

            if (line.getProductName() == null || line.getProductName().isBlank()) {
                line.setProductName(product.getName());
            }
            if (line.getCategoryName() == null || line.getCategoryName().isBlank()) {
                line.setCategoryName(product.getCategory() != null ? product.getCategory().getName() : null);
            }
            if (line.getIsPackagedGood() == null) {
                line.setIsPackagedGood(product.isPackagedGood());
            }
        }

        return order;
    }

    private List<Order> hydrateOrderLines(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return orders;
        }

        boolean needsHydration = false;
        for (Order order : orders) {
            if (order.getLines() != null) {
                for (com.restaurant.pos.order.domain.OrderLine line : order.getLines()) {
                    if (line.getProductId() != null
                            && (line.getProductName() == null || line.getProductName().isBlank()
                                    || line.getCategoryName() == null || line.getCategoryName().isBlank()
                                    || line.getIsPackagedGood() == null)) {
                        needsHydration = true;
                        break;
                    }
                }
            }
            if (needsHydration)
                break;
        }

        if (!needsHydration) {
            return orders;
        }

        List<UUID> productIds = orders.stream()
                .filter(order -> order.getLines() != null)
                .flatMap(order -> order.getLines().stream())
                .map(com.restaurant.pos.order.domain.OrderLine::getProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        if (productIds.isEmpty()) {
            return orders;
        }

        Map<UUID, Product> productsById = productRepository.findByIdIn(productIds).stream()
                .collect(Collectors.toMap(Product::getId, product -> product));

        for (Order order : orders) {
            if (order.getLines() == null)
                continue;
            for (com.restaurant.pos.order.domain.OrderLine line : order.getLines()) {
                Product product = productsById.get(line.getProductId());
                if (product == null)
                    continue;

                if (order.getOrderType() == OrderType.PURCHASE) {
                    if (product.getRecipeLines() != null && !product.getRecipeLines().isEmpty()) {
                        throw new BusinessException(
                                "Product '" + product.getName()
                                        + "' has ingredients and cannot be purchased directly.");
                    }
                }

                if (line.getProductName() == null || line.getProductName().isBlank()) {
                    line.setProductName(product.getName());
                }
                if (line.getCategoryName() == null || line.getCategoryName().isBlank()) {
                    line.setCategoryName(product.getCategory() != null ? product.getCategory().getName() : null);
                }
                if (line.getIsPackagedGood() == null) {
                    line.setIsPackagedGood(product.isPackagedGood());
                }
            }
        }

        return orders;
    }

    private void prepareCustomerFields(Order order) {
        if (order == null)
            return;
        if (order.getOrderType() != null && order.getOrderType() != OrderType.SALE)
            return;

        // If this is a standalone credit customer order, hydrate directly without touching master customer table
        if (order.getCreditCustomerId() != null && order.getCustomerId() == null) {
            hydrateOrderCustomers(order);
            return;
        }

        UUID clientId = order.getClientId();
        UUID orgId = order.getOrgId();
        List<CustomerSelection> selections = customerSelections(order);

        if (selections.isEmpty()) {
            hydrateOrderCustomers(order);
            return;
        }

        order.setCustomers(resolveOrderCustomers(order, selections, clientId, orgId, false));
    }

    private void linkCustomersToSavedOrder(Order order) {
        if (order == null)
            return;
        if (order.getOrderType() != null && order.getOrderType() != OrderType.SALE)
            return;
        if (order.getId() == null) {
            throw new IllegalStateException("Order id is required before linking customers");
        }

        // If this is a standalone credit customer order, skip linking to master customers table
        if (order.getCreditCustomerId() != null && order.getCustomerId() == null) {
            hydrateOrderCustomers(order);
            return;
        }

        UUID clientId = order.getClientId();
        UUID orgId = order.getOrgId();
        List<CustomerSelection> selections = resolvedCustomerSelections(order);
        if (selections.isEmpty()) {
            selections = customerSelections(order);
        }

        if (selections.isEmpty()) {
            hydrateOrderCustomers(order);
            return;
        }

        order.setCustomers(resolveOrderCustomers(order, selections, clientId, orgId, true));
    }

    private List<OrderCustomerDto> resolveOrderCustomers(
            Order order,
            List<CustomerSelection> selections,
            UUID clientId,
            UUID orgId,
            boolean linkToOrder) {
        List<OrderCustomerDto> linkedCustomers = new ArrayList<>();
        Instant attachedAt = Instant.now();
        for (int i = 0; i < selections.size(); i++) {
            CustomerSelection selection = selections.get(i);
            Customer customer = resolveCustomer(clientId, orgId, selection);
            boolean primary = i == 0;
            if (linkToOrder) {
                linkCustomerToOrder(customer, order.getId(), primary, attachedAt);
            }
            Customer saved = customerRepository.save(customer);
            linkedCustomers.add(toOrderCustomerDto(saved, primary));
            if (primary) {
                order.setCustomerId(saved.getId());
                order.setCustomerName(saved.getName());
                order.setCustomerPhone(saved.getPhone());
            }
        }
        return linkedCustomers;
    }

    private void prepareCreditCustomer(Order order, boolean completingAsCredit) {
        if (order == null || (order.getOrderType() != null && order.getOrderType() != OrderType.SALE)) {
            return;
        }
        UUID creditCustomerId = order.getCreditCustomerId();
        if (creditCustomerId == null) {
            if (completingAsCredit) {
                throw new BusinessException("Credit customer is required for credit sale");
            }
            order.setIsCredit(false);
            return;
        }

        ensureCreditLedgerEnabled(order.getOrgId());
        CreditCustomer creditCustomer = creditCustomerRepository
                .findByIdAndClientId(creditCustomerId, order.getClientId())
                .filter(customer -> !"N".equalsIgnoreCase(customer.getIsactive()))
                .orElseThrow(() -> new ResourceNotFoundException("Credit customer not found"));
        if (!"ACTIVE".equalsIgnoreCase(creditCustomer.getStatus())) {
            throw new BusinessException("Credit customer is suspended");
        }
        order.setCreditCustomerId(creditCustomer.getId());
        if (creditCustomer.getLinkedCustomerId() != null) {
            order.setCustomerId(creditCustomer.getLinkedCustomerId());
        }
        order.setCustomerName(creditCustomer.getName());
        order.setCustomerPhone(creditCustomer.getPhone());
        if (completingAsCredit) {
            order.setIsCredit(true);
        } else if (!Boolean.TRUE.equals(order.getIsCredit())) {
            order.setIsCredit(false);
        }
    }

    private void ensureCreditLedgerEnabled(UUID orgId) {
        ConfigurationDto config = orgId != null
                ? configurationService.getEffectiveConfigurationForBranch(orgId)
                : configurationService.getConfiguration();
        if (config == null || !config.isCreditEnabled()) {
            throw new BusinessException("Credit Ledger is not enabled for this organization");
        }
    }

    private boolean shouldLogCreditOrderCreate(Order order) {
        if (order == null) {
            return false;
        }
        return Boolean.TRUE.equals(order.getIsCredit())
                || order.getCreditCustomerId() != null
                || "CREDIT".equalsIgnoreCase(order.getPaymentMethod())
                || "CREDIT".equalsIgnoreCase(order.getReference());
    }

    private void logCreditOrderCreateSuccess(boolean enabled, Order order) {
        if (!enabled) {
            return;
        }
        log.info(
                "credit_order_create_success orderId={} orderNo={} clientId={} orgId={} tableId={} orderStatus={} paymentStatus={} isCredit={} creditCustomerId={} customerId={} grandTotal={} sourceOperationId={} terminalId={}",
                order != null ? order.getId() : null,
                order != null ? order.getOrderNo() : null,
                order != null ? order.getClientId() : null,
                order != null ? order.getOrgId() : null,
                order != null ? order.getTableId() : null,
                order != null ? order.getOrderStatus() : null,
                order != null ? order.getPaymentStatus() : null,
                order != null ? order.getIsCredit() : null,
                order != null ? order.getCreditCustomerId() : null,
                order != null ? order.getCustomerId() : null,
                order != null ? order.getGrandTotal() : null,
                order != null ? order.getSourceOperationId() : null,
                order != null ? order.getTerminalId() : null);
    }

    private void logCreditOrderCreateFailure(boolean enabled, String phase, Order order, RuntimeException ex) {
        if (!enabled) {
            return;
        }
        Throwable root = rootCause(ex);
        log.error(
                "credit_order_create_failed phase={} exception={} rootException={} rootMessage={} orderId={} orderNo={} clientId={} orgId={} tableId={} orderStatus={} paymentStatus={} isCredit={} creditCustomerId={} customerId={} grandTotal={} sourceOperationId={} terminalId={}",
                phase,
                ex.getClass().getName(),
                root.getClass().getName(),
                safeLogMessage(root.getMessage()),
                order != null ? order.getId() : null,
                order != null ? order.getOrderNo() : null,
                order != null ? order.getClientId() : null,
                order != null ? order.getOrgId() : null,
                order != null ? order.getTableId() : null,
                order != null ? order.getOrderStatus() : null,
                order != null ? order.getPaymentStatus() : null,
                order != null ? order.getIsCredit() : null,
                order != null ? order.getCreditCustomerId() : null,
                order != null ? order.getCustomerId() : null,
                order != null ? order.getGrandTotal() : null,
                order != null ? order.getSourceOperationId() : null,
                order != null ? order.getTerminalId() : null,
                ex);
    }

    private Throwable rootCause(Throwable throwable) {
        Throwable current = throwable;
        while (current != null && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current != null ? current : throwable;
    }

    private String safeLogMessage(String message) {
        if (message == null) {
            return null;
        }
        return message.replace('\r', ' ').replace('\n', ' ');
    }

    private Customer resolveCustomer(UUID clientId, UUID orgId, CustomerSelection selection) {
        if (selection.id() != null) {
            return customerRepository.findByIdAndClientId(selection.id(), clientId)
                    .orElseThrow(() -> new ResourceNotFoundException("Customer not found"));
        }

        String phone = normalizePhone(selection.phone());
        if (phone != null) {
            Optional<Customer> existing = customerRepository.findFirstByPhoneAndClientIdOrderByCreatedAtAsc(phone,
                    clientId);
            if (existing.isPresent()) {
                Customer customer = existing.get();
                if ((customer.getName() == null || customer.getName().isBlank()) && selection.name() != null) {
                    customer.setName(selection.name());
                }
                return customer;
            }
        }

        Customer newCustomer = Customer.builder()
                .name(selection.name() != null && !selection.name().isBlank() ? selection.name().trim() : "")
                .phone(phone)
                .customerCategory("REGULAR")
                .build();
        newCustomer.setClientId(clientId);
        newCustomer.setOrgId(orgId);
        return newCustomer;
    }

    private void linkCustomerToOrder(Customer customer, UUID orderId, boolean primary, Instant attachedAt) {
        if (orderId == null) {
            throw new IllegalStateException("Order id is required before linking customers");
        }
        if (customer.getOrderLinks() == null) {
            customer.setOrderLinks(new ArrayList<>());
        }
        customer.getOrderLinks().removeIf(link -> Objects.equals(orderId, link.getOrderId()));
        customer.getOrderLinks().add(Customer.OrderLink.builder()
                .orderId(orderId)
                .isPrimary(primary)
                .attachedAt(attachedAt.toString())
                .build());
    }

    private List<CustomerSelection> customerSelections(Order order) {
        Map<String, CustomerSelection> selections = new LinkedHashMap<>();
        JsonNode raw = normalizeCustomerIdsNode(order.getCustomerIds());
        if (raw != null && raw.isArray()) {
            raw.forEach(node -> addCustomerSelection(selections, fromCustomerNode(node)));
        } else if (raw != null) {
            addCustomerSelection(selections, fromCustomerNode(raw));
        }

        if (order.getCustomerId() != null) {
            addCustomerSelection(selections, new CustomerSelection(order.getCustomerId(), null, null));
        } else if (order.getCreditCustomerId() == null) {
            if ((order.getCustomerName() != null && !order.getCustomerName().isBlank())
                    || (order.getCustomerPhone() != null && !order.getCustomerPhone().isBlank())) {
                addCustomerSelection(selections,
                        new CustomerSelection(null, order.getCustomerName(), order.getCustomerPhone()));
            }
        }
        return selections.values().stream()
                .filter(selection -> selection.id() != null
                        || (selection.name() != null && !selection.name().isBlank())
                        || (selection.phone() != null && !selection.phone().isBlank()))
                .toList();
    }

    private List<CustomerSelection> resolvedCustomerSelections(Order order) {
        if (order.getCustomers() == null || order.getCustomers().isEmpty()) {
            return List.of();
        }
        Map<String, CustomerSelection> selections = new LinkedHashMap<>();
        order.getCustomers().forEach(customer -> addCustomerSelection(
                selections,
                new CustomerSelection(customer.getId(), customer.getName(), customer.getPhone())));
        return selections.values().stream()
                .filter(selection -> selection.id() != null
                        || (selection.name() != null && !selection.name().isBlank())
                        || (selection.phone() != null && !selection.phone().isBlank()))
                .toList();
    }

    private JsonNode normalizeCustomerIdsNode(JsonNode raw) {
        if (raw == null || raw.isNull()) {
            return null;
        }
        if (raw.isTextual()) {
            String text = raw.asText();
            if (text == null || text.isBlank()) {
                return null;
            }
            try {
                return objectMapper.readTree(text);
            } catch (Exception ignored) {
                return null;
            }
        }
        return raw;
    }

    private CustomerSelection fromCustomerNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return new CustomerSelection(parseUuid(node.asText()), null, null);
        }
        UUID id = parseUuid(textValue(node, "id"));
        String name = textValue(node, "name");
        String phone = textValue(node, "phone");
        return new CustomerSelection(id, name, phone);
    }

    private void addCustomerSelection(Map<String, CustomerSelection> selections, CustomerSelection selection) {
        if (selection == null) {
            return;
        }
        String phone = normalizePhone(selection.phone());
        String key = selection.id() != null
                ? "id:" + selection.id()
                : phone != null ? "phone:" + phone : "name:" + String.valueOf(selection.name()).trim().toLowerCase();
        selections.putIfAbsent(key, new CustomerSelection(selection.id(), trimToNull(selection.name()), phone));
    }

    private UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private String textValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizePhone(String phone) {
        if (phone == null) {
            return null;
        }
        String normalized = phone.trim().replaceAll("[\\s()\\-]", "");
        return normalized.isBlank() ? null : normalized;
    }

    private Order hydrateOrder(Order order) {
        Order hydrated = hydrateOrderCustomers(hydrateOrderLines(order));
        if (hydrated != null) {
            attachLinkedTables(List.of(hydrated));
        }
        return hydrated;
    }

    private List<Order> hydrateOrders(List<Order> orders) {
        List<Order> hydrated = hydrateOrderCustomers(hydrateOrderLines(orders));
        attachLinkedTables(hydrated);
        return hydrated;
    }

    /** Page variant of {@link #hydrateOrder}: linked tables for the whole page are fetched in bulk. */
    private Page<Order> hydratePage(Page<Order> page) {
        Page<Order> hydrated = page.map(order -> hydrateOrderCustomers(hydrateOrderLines(order)));
        attachLinkedTables(hydrated.getContent());
        return hydrated;
    }

    /** Fills each dine-in order's transient linkedTables with one bulk query for the whole list. */
    private void attachLinkedTables(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return;
        }
        List<UUID> orderIds = orders.stream()
                .filter(order -> order != null && order.getId() != null && order.getTableId() != null)
                .map(Order::getId)
                .toList();
        if (orderIds.isEmpty()) {
            return;
        }
        Map<UUID, List<com.restaurant.pos.order.dto.LinkedTableDto>> byOrder =
                orderTableService.linkedTablesByOrderId(orderIds);
        for (Order order : orders) {
            if (order != null && order.getId() != null) {
                order.setLinkedTables(byOrder.getOrDefault(order.getId(), new ArrayList<>()));
            }
        }
    }

    private Order hydrateOrderCustomers(Order order) {
        if (order == null || order.getClientId() == null || order.getId() == null) {
            return order;
        }
        List<Customer> linked = new ArrayList<>(customerRepository.findByClientIdAndOrderLink(
                order.getClientId(),
                orderNeedle(order.getId(), false),
                orderNeedle(order.getId(), true)));
        if (linked.isEmpty() && order.getCustomerId() != null) {
            customerRepository.findByIdAndClientId(order.getCustomerId(), order.getClientId()).ifPresent(linked::add);
        }
        List<OrderCustomerDto> customers = new ArrayList<>();
        for (int i = 0; i < linked.size(); i++) {
            Customer customer = linked.get(i);
            boolean primary = isPrimaryForOrder(customer, order.getId()) || i == 0;
            customers.add(toOrderCustomerDto(customer, primary));
        }
        if (customers.isEmpty() && order.getCreditCustomerId() != null) {
            creditCustomerRepository.findById(order.getCreditCustomerId())
                    .ifPresent(cc -> {
                        OrderCustomerDto dto = OrderCustomerDto.builder()
                                .id(cc.getLinkedCustomerId() != null ? cc.getLinkedCustomerId() : cc.getId())
                                .name(cc.getName())
                                .phone(cc.getPhone())
                                .primary(true)
                                .build();
                        customers.add(dto);
                        order.setCustomerName(cc.getName());
                        order.setCustomerPhone(cc.getPhone());
                    });
        }
        customers.sort((a, b) -> Boolean.compare(!a.isPrimary(), !b.isPrimary()));
        order.setCustomers(customers);
        customers.stream().filter(OrderCustomerDto::isPrimary).findFirst().ifPresent(primary -> {
            if (order.getCreditCustomerId() == null) {
                order.setCustomerId(primary.getId());
            }
            order.setCustomerName(primary.getName());
            order.setCustomerPhone(primary.getPhone());
        });
        if (!customers.isEmpty() && (order.getCustomerName() == null || order.getCustomerName().isBlank())) {
            OrderCustomerDto first = customers.get(0);
            order.setCustomerName(first.getName());
            order.setCustomerPhone(first.getPhone());
        }
        return order;
    }

    private List<Order> hydrateOrderCustomers(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return orders;
        }

        List<UUID> orderIds = orders.stream()
                .map(Order::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        if (orderIds.isEmpty()) {
            return orders;
        }

        UUID clientId = orders.stream()
                .map(Order::getClientId)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);

        if (clientId == null) {
            return orders;
        }

        Set<String> orderIdStrings = orderIds.stream()
                .filter(java.util.Objects::nonNull)
                .map(UUID::toString)
                .collect(Collectors.toSet());

        // 1. Fetch all customers linked to any of the orderIds in ONE query
        List<Customer> linkedCustomers = orderIdStrings.isEmpty() ? List.of()
                : customerRepository.findByClientIdAndOrderIds(clientId, orderIdStrings);

        // Map orderId -> List of linked customers
        Map<UUID, List<Customer>> orderIdToCustomers = new java.util.HashMap<>();
        for (Customer customer : linkedCustomers) {
            if (customer.getOrderLinks() != null) {
                for (Customer.OrderLink link : customer.getOrderLinks()) {
                    if (link.getOrderId() != null) {
                        orderIdToCustomers.computeIfAbsent(link.getOrderId(), k -> new ArrayList<>()).add(customer);
                    }
                }
            }
        }

        // 2. Fetch direct customers by customerId in ONE query if not already fetched
        List<UUID> directCustomerIds = orders.stream()
                .map(Order::getCustomerId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        Map<UUID, Customer> directCustomerMap = new java.util.HashMap<>();
        if (!directCustomerIds.isEmpty()) {
            List<Customer> directCustomers = customerRepository.findByIdInAndClientId(directCustomerIds, clientId);
            for (Customer c : directCustomers) {
                directCustomerMap.put(c.getId(), c);
            }
        }

        // 3. Fetch direct credit customers in ONE query if not already fetched
        List<UUID> creditCustomerIds = orders.stream()
                .map(Order::getCreditCustomerId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        Map<UUID, CreditCustomer> directCreditCustomerMap = new java.util.HashMap<>();
        if (!creditCustomerIds.isEmpty()) {
            List<CreditCustomer> creditCustomers = creditCustomerRepository.findAllById(creditCustomerIds);
            for (CreditCustomer cc : creditCustomers) {
                directCreditCustomerMap.put(cc.getId(), cc);
            }
        }

        // 4. Hydrate each order
        for (Order order : orders) {
            if (order.getId() == null) {
                continue;
            }
            List<Customer> linked = orderIdToCustomers.getOrDefault(order.getId(), new ArrayList<>());

            // Sort linked customers so the primary one is first
            linked.sort((c1, c2) -> {
                boolean p1 = isPrimaryForOrder(c1, order.getId());
                boolean p2 = isPrimaryForOrder(c2, order.getId());
                return Boolean.compare(!p1, !p2);
            });

            if (linked.isEmpty() && order.getCustomerId() != null) {
                Customer dc = directCustomerMap.get(order.getCustomerId());
                if (dc != null) {
                    linked.add(dc);
                }
            }

            List<OrderCustomerDto> customers = new ArrayList<>();
            for (int i = 0; i < linked.size(); i++) {
                Customer customer = linked.get(i);
                boolean primary = isPrimaryForOrder(customer, order.getId()) || i == 0;
                customers.add(toOrderCustomerDto(customer, primary));
            }
            if (customers.isEmpty() && order.getCreditCustomerId() != null) {
                CreditCustomer cc = directCreditCustomerMap.get(order.getCreditCustomerId());
                if (cc != null) {
                    OrderCustomerDto dto = OrderCustomerDto.builder()
                            .id(cc.getLinkedCustomerId() != null ? cc.getLinkedCustomerId() : cc.getId())
                            .name(cc.getName())
                            .phone(cc.getPhone())
                            .primary(true)
                            .build();
                    customers.add(dto);
                    order.setCustomerName(cc.getName());
                    order.setCustomerPhone(cc.getPhone());
                }
            }
            customers.sort((a, b) -> Boolean.compare(!a.isPrimary(), !b.isPrimary()));
            order.setCustomers(customers);
            customers.stream().filter(OrderCustomerDto::isPrimary).findFirst().ifPresent(primary -> {
                if (order.getCreditCustomerId() == null) {
                    order.setCustomerId(primary.getId());
                }
                order.setCustomerName(primary.getName());
                order.setCustomerPhone(primary.getPhone());
            });
            if (!customers.isEmpty() && (order.getCustomerName() == null || order.getCustomerName().isBlank())) {
                OrderCustomerDto first = customers.get(0);
                order.setCustomerName(first.getName());
                order.setCustomerPhone(first.getPhone());
            }
        }

        return orders;
    }

    private OrderSummaryDto toOrderSummary(Order hydrated) {
        List<OrderCustomerDto> customers = hydrated.getCustomers() == null ? new ArrayList<>() : new ArrayList<>(hydrated.getCustomers());
        OrderCustomerDto primaryCustomer = customers.stream()
                .filter(OrderCustomerDto::isPrimary)
                .findFirst()
                .orElse(customers.isEmpty() ? null : customers.get(0));

        String custName = primaryCustomer != null ? primaryCustomer.getName() : hydrated.getCustomerName();
        String custPhone = primaryCustomer != null ? primaryCustomer.getPhone() : hydrated.getCustomerPhone();

        if ((custName == null || custName.isBlank()) && hydrated.getCreditCustomerId() != null) {
            CreditCustomer cc = creditCustomerRepository.findById(hydrated.getCreditCustomerId()).orElse(null);
            if (cc != null) {
                custName = cc.getName();
                custPhone = cc.getPhone();
                if (customers.isEmpty()) {
                    OrderCustomerDto dto = OrderCustomerDto.builder()
                            .id(cc.getLinkedCustomerId() != null ? cc.getLinkedCustomerId() : cc.getId())
                            .name(cc.getName())
                            .phone(cc.getPhone())
                            .primary(true)
                            .build();
                    customers.add(dto);
                }
            }
        }

        BigDecimal ro = hydrated.getRoundOffAmount();
        if (ro == null && hydrated.getGrandTotal() != null && hydrated.getTotalAmount() != null) {
            ro = hydrated.getGrandTotal().subtract(hydrated.getTotalAmount());
        }
        Instant resolvedOrderDate = hydrated.getOrderDate();
        if (resolvedOrderDate == null && hydrated.getCreatedAt() != null) {
            ZoneId zoneId = timezoneResolver.resolveTimezone(hydrated.getClientId(), hydrated.getOrgId());
            resolvedOrderDate = hydrated.getCreatedAt().atZone(java.time.ZoneOffset.UTC).withZoneSameInstant(zoneId).toInstant();
        }

        return OrderSummaryDto.builder()
                .id(hydrated.getId())
                .orderNo(hydrated.getOrderNo())
                .orderType(hydrated.getOrderType())
                .orderStatus(hydrated.getOrderStatus())
                .paymentStatus(hydrated.getPaymentStatus())
                .fulfillmentType(hydrated.getFulfillmentType())
                .tableId(hydrated.getTableId())
                .tableNumber(hydrated.getTableNumber())
                .tableLabel(OrderDtoMapper.buildTableLabel(hydrated.getTableNumber(), hydrated.getLinkedTables()))
                .linkedTables(hydrated.getLinkedTables() != null ? hydrated.getLinkedTables() : new ArrayList<>())
                .customerId(primaryCustomer != null ? primaryCustomer.getId() : hydrated.getCustomerId())
                .customerName(custName)
                .customerPhone(custPhone)
                .isCredit(hydrated.getIsCredit())
                .creditCustomerId(hydrated.getCreditCustomerId())
                .customers(customers)
                .totalAmount(hydrated.getTotalAmount())
                .totalTaxAmount(hydrated.getTotalTaxAmount())
                .totalDiscountAmount(hydrated.getTotalDiscountAmount())
                .grandTotal(hydrated.getGrandTotal())
                .grossAmount(hydrated.getGrossAmount())
                .roundOffAmount(ro)
                .discountCalculationVersion(hydrated.getDiscountCalculationVersion())
                .orderDate(resolvedOrderDate)
                .createdAt(hydrated.getCreatedAt())
                .updatedAt(hydrated.getUpdatedAt())
                .createdBy(resolveUserDisplayName(hydrated.getCreatedBy()))
                .updatedBy(resolveUserDisplayName(hydrated.getUpdatedBy()))
                .invoiceNo(hydrated.getInvoiceNo())
                .dailyBillNo(hydrated.getDailyBillNo())
                .paymentNo(hydrated.getPaymentNo())
                .paymentMethod(resolveCombinedOrderPaymentMethod(hydrated))
                .description(hydrated.getDescription())
                .lines(toOrderLineSummaries(hydrated.getLines()))
                .warehouseId(hydrated.getWarehouseId())
                .vendorId(hydrated.getVendorId())
                .orgId(hydrated.getOrgId())
                .clientId(hydrated.getClientId())
                .build();
    }

    private String resolveCombinedOrderPaymentMethod(Order hydrated) {
        if (hydrated == null || hydrated.getId() == null)
            return null;
        try {
            List<Payment> payments = paymentRepository.findByOrderId(hydrated.getId());
            if (payments != null && !payments.isEmpty()) {
                Set<String> methods = new LinkedHashSet<>();
                for (Payment p : payments) {
                    if (p != null && "Y".equalsIgnoreCase(p.getIsactive())
                            && !"VOID".equalsIgnoreCase(p.getDocStatus())) {
                        if (p.getPaymentMethod() != null && !p.getPaymentMethod().isBlank()) {
                            methods.add(p.getPaymentMethod().trim());
                        }
                    }
                }
                if (!methods.isEmpty()) {
                    return String.join(", ", methods);
                }
            }
        } catch (Exception ignored) {
        }
        return firstNonBlank(hydrated.getPaymentMethod(), hydrated.getReference());
    }

    private List<OrderLineSummaryDto> toOrderLineSummaries(List<OrderLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        return lines.stream()
                .filter(OrderLine::isActive)
                .map(line -> OrderLineSummaryDto.builder()
                        .id(line.getId())
                        .productId(line.getProductId())
                        .variantId(line.getVariantId())
                        .productName(line.getProductName())
                        .categoryName(line.getCategoryName())
                        .isPackagedGood(line.getIsPackagedGood())
                        .quantity(line.getQuantity())
                        .unitOfMeasure(line.getUnitOfMeasure())
                        .uomPrecision(line.getUomPrecision())
                        .unitPrice(line.getUnitPrice())
                        .taxRate(line.getTaxRate())
                        .taxAmount(line.getTaxAmount())
                        .discountAmount(line.getDiscountAmount())
                        .lineTotal(line.getLineTotal())
                        // GST Enrichment Fields (V1_110)
                        .grossLineAmount(line.getGrossLineAmount())
                        .unitPriceExTax(line.getUnitPriceExTax())
                        .taxableAmount(line.getTaxableAmount())
                        .taxType(line.getTaxType())
                        .taxSnapshotRate(line.getTaxSnapshotRate())
                        .taxCode(line.getTaxCode())
                        .taxName(line.getTaxName())
                        .manualDiscountAmount(line.getManualDiscountAmount())
                        .manualDiscountPercent(line.getManualDiscountPercent())
                        .allocatedOrderDiscount(line.getAllocatedOrderDiscount())
                        .description(line.getDescription())
                        .build())
                .toList();
    }

    private List<OrderSummaryDto> mergeOrderSummaries(List<OrderSummaryDto> first, List<OrderSummaryDto> second) {
        Map<UUID, OrderSummaryDto> merged = new LinkedHashMap<>();
        first.forEach(order -> {
            if (order.getId() != null)
                merged.put(order.getId(), order);
        });
        second.forEach(order -> {
            if (order.getId() != null)
                merged.putIfAbsent(order.getId(), order);
        });
        return new ArrayList<>(merged.values());
    }

    private int clampPageSize(int requestedSize) {
        int safe = requestedSize > 0 ? requestedSize : DEFAULT_HISTORY_PAGE_SIZE;
        return Math.min(safe, MAX_HISTORY_PAGE_SIZE);
    }

    private void validateHistoryWindow(Instant fromDate, Instant toDate) {
        if (fromDate == null || toDate == null) {
            return;
        }
        if (fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("fromDate must be before toDate");
        }
        if (Duration.between(fromDate, toDate).compareTo(MAX_HISTORY_WINDOW) > 0) {
            throw new IllegalArgumentException("Order history range cannot exceed 31 days");
        }
    }

    private String normalizeHistorySearch(String searchTerm) {
        if (searchTerm == null) {
            return null;
        }
        String trimmed = searchTerm.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private String likePattern(String searchTerm) {
        return "%" + searchTerm.toLowerCase()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private Set<UUID> findCustomerSearchCustomerIds(UUID tenantId, UUID orgId, String searchTerm) {
        if (searchTerm == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(customerRepository.findIdsByClientAndOrgAndSearch(
                tenantId,
                orgId,
                likePattern(searchTerm)));
    }

    private Set<UUID> findCustomerSearchOrderIds(UUID tenantId, UUID orgId, String searchTerm) {
        if (searchTerm == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(customerRepository.findLinkedOrderIdsByClientAndOrgAndCustomerSearch(
                tenantId,
                orgId,
                likePattern(searchTerm)));
    }

    private Specification<Order> salesHistorySpec(
            UUID orgId,
            UUID terminalId,
            Instant fromDate,
            Instant toDate,
            String searchTerm,
            boolean exactDocumentSearch,
            Set<UUID> customerIds,
            Set<UUID> customerOrderIds,
            String status) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            UUID tenantId = TenantContext.getCurrentTenant();

            predicates.add(cb.equal(root.get("clientId"), tenantId));
            if (orgId != null) {
                predicates.add(cb.equal(root.get("orgId"), orgId));
            }
            if (terminalId != null) {
                predicates.add(cb.equal(root.get("terminalId"), terminalId));
            }
            predicates.add(cb.equal(root.get("orderType"), OrderType.SALE));

            if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
                if ("CONFIRMED_COMPLETED".equalsIgnoreCase(status)
                        || "COMPLETED_AND_RECEIVED".equalsIgnoreCase(status)) {
                    predicates.add(cb.or(
                            cb.equal(root.get("orderStatus"), "CONFIRMED"),
                            cb.equal(root.get("orderStatus"), "COMPLETED")));
                    predicates.add(cb.equal(root.get("isactive"), "Y"));
                    predicates.add(cb.notEqual(root.get("orderStatus"), "VOID"));
                    predicates.add(cb.equal(cb.locate(root.get("orderNo"), "_VOID_"), 0));
                } else if ("VOID".equalsIgnoreCase(status)) {
                    predicates.add(cb.or(
                            cb.equal(root.get("isactive"), "N"),
                            cb.equal(root.get("orderStatus"), "VOID")));
                } else if ("PAID".equalsIgnoreCase(status)) {
                    predicates.add(cb.equal(root.get("paymentStatus"), "PAID"));
                    predicates.add(cb.equal(root.get("isactive"), "Y"));
                    predicates.add(cb.notEqual(root.get("orderStatus"), "VOID"));
                    predicates.add(cb.equal(cb.locate(root.get("orderNo"), "_VOID_"), 0));
                } else {
                    predicates.add(cb.equal(root.get("orderStatus"), status));
                    predicates.add(cb.equal(root.get("isactive"), "Y"));
                    predicates.add(cb.notEqual(root.get("orderStatus"), "VOID"));
                    predicates.add(cb.equal(cb.locate(root.get("orderNo"), "_VOID_"), 0));
                }
            } else {
                predicates.add(cb.equal(root.get("isactive"), "Y"));
                predicates.add(cb.notEqual(root.get("orderStatus"), "VOID"));
                predicates.add(cb.equal(cb.locate(root.get("orderNo"), "_VOID_"), 0));
            }

            if (!exactDocumentSearch) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("orderDate"), fromDate));
                predicates.add(cb.lessThanOrEqualTo(root.get("orderDate"), toDate));
            }

            if (searchTerm != null) {
                String lowered = searchTerm.toLowerCase();
                if (exactDocumentSearch) {
                    predicates.add(cb.or(
                            cb.equal(cb.lower(root.get("orderNo")), lowered),
                            cb.equal(cb.lower(root.get("invoiceNo")), lowered),
                            cb.equal(cb.lower(root.get("paymentNo")), lowered)));
                } else {
                    String pattern = likePattern(searchTerm);
                    List<Predicate> searchPredicates = new ArrayList<>();
                    searchPredicates.add(cb.like(cb.lower(root.get("orderNo")), pattern, '\\'));
                    searchPredicates.add(cb.like(cb.lower(root.get("invoiceNo")), pattern, '\\'));
                    searchPredicates.add(cb.like(cb.lower(root.get("paymentNo")), pattern, '\\'));
                    searchPredicates.add(cb.like(cb.lower(root.get("tableNumber")), pattern, '\\'));
                    if (customerIds != null && !customerIds.isEmpty()) {
                        searchPredicates.add(root.get("customerId").in(customerIds));
                    }
                    if (customerOrderIds != null && !customerOrderIds.isEmpty()) {
                        searchPredicates.add(root.get("id").in(customerOrderIds));
                    }
                    predicates.add(cb.or(searchPredicates.toArray(new Predicate[0])));
                }
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private String orderNeedle(UUID orderId, boolean primary) {
        if (primary) {
            return "[{\"orderId\":\"" + orderId + "\",\"isPrimary\":true}]";
        }
        return "[{\"orderId\":\"" + orderId + "\"}]";
    }

    private boolean isPrimaryForOrder(Customer customer, UUID orderId) {
        if (orderId == null || customer.getOrderLinks() == null) {
            return false;
        }
        return customer.getOrderLinks().stream()
                .anyMatch(
                        link -> Objects.equals(orderId, link.getOrderId()) && Boolean.TRUE.equals(link.getIsPrimary()));
    }

    private OrderCustomerDto toOrderCustomerDto(Customer customer, boolean primary) {
        return OrderCustomerDto.builder()
                .id(customer.getId())
                .name(customer.getName())
                .phone(customer.getPhone())
                .primary(primary)
                .build();
    }

    private record CustomerSelection(UUID id, String name, String phone) {
    }

    public List<Order> getOrders(String status) {
        UUID tenantId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);
        List<String> statuses = (status != null && !status.isEmpty()) ? Arrays.asList(status.split(",")) : null;

        List<Order> orders;
        if (orgId == null) {
            if (statuses != null)
                orders = orderRepository.findByClientIdAndOrderStatusInOrderByCreatedAtDesc(tenantId, statuses);
            else
                orders = orderRepository.findByClientIdOrderByCreatedAtDesc(tenantId);
        } else {
            if (statuses != null)
                orders = orderRepository.findByClientIdAndOrgIdAndOrderStatusInOrderByCreatedAtDesc(tenantId, orgId,
                        statuses);
            else
                orders = orderRepository.findByClientIdAndOrgIdOrderByCreatedAtDesc(tenantId, orgId);
        }

        // Lazy generate documents for completed orders that are missing them
        orders.stream()
                .filter(o -> "COMPLETED".equalsIgnoreCase(o.getOrderStatus())
                        && (o.getInvoiceNo() == null || o.getInvoiceNo().isEmpty()))
                .forEach(o -> {
                    try {
                        generateInvoice(o);
                    } catch (Exception ignored) {
                    }
                });

        return hydrateOrders(orders);
    }

    public List<Order> getOrders() {
        return getOrders(null);
    }

    public Page<Order> getOrders(String status, Pageable pageable) {
        UUID tenantId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);
        List<String> statuses = (status != null && !status.isEmpty()) ? Arrays.asList(status.split(",")) : null;

        Page<Order> ordersPage;
        if (orgId == null) {
            if (statuses != null) {
                ordersPage = orderRepository.findByClientIdAndOrderStatusIn(tenantId, statuses, pageable);
            } else {
                ordersPage = orderRepository.findByClientId(tenantId, pageable);
            }
        } else {
            if (statuses != null) {
                ordersPage = orderRepository.findByClientIdAndOrgIdAndOrderStatusIn(tenantId, orgId, statuses,
                        pageable);
            } else {
                ordersPage = orderRepository.findByClientIdAndOrgId(tenantId, orgId, pageable);
            }
        }

        // Lazy generate documents for completed orders that are missing them
        ordersPage.getContent().stream()
                .filter(o -> "COMPLETED".equalsIgnoreCase(o.getOrderStatus())
                        && (o.getInvoiceNo() == null || o.getInvoiceNo().isEmpty()))
                .forEach(o -> {
                    try {
                        generateInvoice(o);
                    } catch (Exception ignored) {
                    }
                });

        return hydratePage(ordersPage);
    }

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<Order> getOrdersByType(OrderType orderType,
            org.springframework.data.domain.Pageable pageable) {
        UUID tenantId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);
        org.springframework.data.domain.Page<Order> page;
        if (orgId == null) {
            page = orderRepository.findByClientIdAndOrderTypeOrderByCreatedAtDesc(tenantId, orderType, pageable);
        } else {
            page = orderRepository.findByClientIdAndOrgIdAndOrderTypeOrderByCreatedAtDesc(tenantId, orgId, orderType,
                    pageable);
        }
        return hydratePage(page);
    }

    @Transactional(readOnly = true)
    public List<OrderSummaryDto> getLiveSalesOrders() {
        UUID tenantId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);
        List<Order> orders = orderRepository.findLiveOrders(tenantId, orgId, OrderType.SALE, CLOSED_SALE_STATUSES);
        hydrateOrders(orders);
        warmUserNameCache(orders);
        try {
            return orders.stream()
                    .map(this::toOrderSummary)
                    .toList();
        } finally {
            userNameCache.get().clear();
        }
    }

    @Transactional(readOnly = true)
    public Page<OrderSummaryDto> getSalesOrderHistory(Instant fromDate, Instant toDate, int page, int size,
            String searchTerm) {
        return getSalesOrderHistory(fromDate, toDate, page, size, searchTerm, null, null, null);
    }

    @Transactional(readOnly = true)
    public Page<OrderSummaryDto> getSalesOrderHistory(Instant fromDate, Instant toDate, int page, int size,
            String searchTerm, String status) {
        return getSalesOrderHistory(fromDate, toDate, page, size, searchTerm, status, null, null);
    }

    @Transactional(readOnly = true)
    public Page<OrderSummaryDto> getSalesOrderHistory(Instant fromDate, Instant toDate, int page, int size,
            String searchTerm, String status, UUID paramOrgId, UUID terminalId) {
        Instant effectiveTo = toDate != null ? toDate : Instant.now();
        Instant effectiveFrom = fromDate != null ? fromDate : effectiveTo.minus(DEFAULT_HISTORY_WINDOW);
        validateHistoryWindow(effectiveFrom, effectiveTo);
        String normalizedSearch = normalizeHistorySearch(searchTerm);

        Pageable pageable = PageRequest.of(
                Math.max(page, 0),
                clampPageSize(size),
                Sort.by(Sort.Order.desc("orderDate"), Sort.Order.desc("createdAt")));

        UUID orgId;
        if (SecurityUtils.isSuperAdmin()) {
            orgId = branchContext.getSelectedReadOrgId(paramOrgId);
        } else {
            orgId = TenantContext.getCurrentOrg();
        }
        if (normalizedSearch != null) {
            Page<Order> exactDocumentMatches = orderRepository.findAll(
                    salesHistorySpec(orgId, terminalId, null, null, normalizedSearch, true, Set.of(), Set.of(), status),
                    pageable);
            if (exactDocumentMatches.hasContent()) {
                hydrateOrders(exactDocumentMatches.getContent());
                warmUserNameCache(exactDocumentMatches.getContent());
                try {
                    return exactDocumentMatches.map(this::toOrderSummary);
                } finally {
                    userNameCache.get().clear();
                }
            }
        }

        UUID tenantId = TenantContext.getCurrentTenant();
        Set<UUID> customerIds = normalizedSearch == null
                ? Set.of()
                : findCustomerSearchCustomerIds(tenantId, orgId, normalizedSearch);
        Set<UUID> customerOrderIds = normalizedSearch == null
                ? Set.of()
                : findCustomerSearchOrderIds(tenantId, orgId, normalizedSearch);

        Page<Order> pageResult = orderRepository.findAll(
                salesHistorySpec(orgId, terminalId, effectiveFrom, effectiveTo, normalizedSearch, false, customerIds,
                        customerOrderIds, status),
                pageable);
        hydrateOrders(pageResult.getContent());
        warmUserNameCache(pageResult.getContent());
        try {
            return pageResult.map(this::toOrderSummary);
        } finally {
            userNameCache.get().clear();
        }
    }

    @Transactional(readOnly = true)
    public List<OrderSummaryDto> getSyncBootstrapOrders() {
        List<OrderSummaryDto> live = getLiveSalesOrders();
        Page<OrderSummaryDto> recent = getSalesOrderHistory(
                Instant.now().minus(DEFAULT_HISTORY_WINDOW),
                Instant.now(),
                0,
                MAX_HISTORY_PAGE_SIZE,
                null);
        return mergeOrderSummaries(live, recent.getContent());
    }

    @Transactional(readOnly = true)
    public List<OrderSummaryDto> getChangedSalesOrders(Instant since) {
        Instant safeSince = since != null ? since : Instant.now().minus(Duration.ofMinutes(15));
        LocalDateTime updatedAfter = LocalDateTime.ofInstant(safeSince, ZoneOffset.UTC);
        UUID tenantId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);
        org.springframework.data.domain.Slice<Order> changedSlice = orderRepository.findChangedOrders(
                tenantId,
                orgId,
                OrderType.SALE,
                updatedAfter,
                PageRequest.of(0, MAX_SYNC_ORDER_CHANGES));
        List<Order> changed = changedSlice.getContent();
        hydrateOrders(changed);
        warmUserNameCache(changed);
        try {
            return changed.stream()
                    .map(this::toOrderSummary)
                    .toList();
        } finally {
            userNameCache.get().clear();
        }
    }

    @Transactional(readOnly = true)
    public List<Order> searchOrders(com.restaurant.pos.order.dto.OrderSearchCriteria criteria) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);

        org.springframework.data.jpa.domain.Specification<Order> spec = com.restaurant.pos.order.spec.OrderSpecification
                .filterBy(criteria, clientId, orgId);

        return hydrateOrders(orderRepository.findAll(spec, org.springframework.data.domain.Sort
                .by(org.springframework.data.domain.Sort.Direction.DESC, "createdAt")));
    }

    @Transactional(readOnly = true)
    public Page<Order> searchOrders(com.restaurant.pos.order.dto.OrderSearchCriteria criteria, Pageable pageable) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);

        org.springframework.data.jpa.domain.Specification<Order> spec = com.restaurant.pos.order.spec.OrderSpecification
                .filterBy(criteria, clientId, orgId);

        return hydratePage(orderRepository.findAll(spec, pageable));
    }

    @Transactional(readOnly = true)
    public Order getOrder(UUID id) {
        UUID tenantId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);
        Order order;
        if (orgId == null) {
            order = hydrateOrder(orderRepository.findByIdAndClientId(id, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Order not found or access denied")));
        } else {
            order = hydrateOrder(orderRepository.findByIdAndClientIdAndOrgId(id, tenantId, orgId)
                    .orElseThrow(() -> new ResourceNotFoundException("Order not found or access denied")));
        }

        if ("VOID".equalsIgnoreCase(order.getOrderStatus()) || "N".equalsIgnoreCase(order.getIsactive())) {
            String baseOrderNo = order.getOrderNo();
            if (baseOrderNo != null && baseOrderNo.contains("_VOID_")) {
                baseOrderNo = baseOrderNo.substring(0, baseOrderNo.indexOf("_VOID_"));
            }
            Optional<Order> activeOrder = orgId == null
                    ? orderRepository.findActiveByOrderNoAndClientId(baseOrderNo, tenantId)
                    : orderRepository.findActiveByOrderNoAndClientIdAndOrgId(baseOrderNo, tenantId, orgId);
            if (activeOrder.isPresent()) {
                return hydrateOrder(activeOrder.get());
            }
        }
        return order;
    }

    @Transactional
    public Order createOrder(Order order) {
        log.info("Creating order: {} | Tenant: {} | Org: {}", order, TenantContext.getCurrentTenant(),
                TenantContext.getCurrentOrg());
        String requestedInvoiceNo = order.getOfflineInvoiceNo();
        String requestedPaymentNo = order.getOfflinePaymentNo();

        boolean logCreditDiagnostics = shouldLogCreditOrderCreate(order);
        String diagnosticPhase = "resolve_context";
        try {
            order.setClientId(TenantContext.getCurrentTenant());
            order.setOrgId(resolveOrderWriteOrgId(order));
            prepareSourceFields(order);
            List<UUID> additionalTableIds = validateAdditionalTableIds(order);

            if (order.getWarehouseId() == null && order.getOrgId() != null) {
                try {
                    inventoryService.findDefaultWarehouse(order.getClientId(), order.getOrgId())
                            .ifPresent(wh -> order.setWarehouseId(wh.getId()));
                } catch (Exception e) {
                    log.debug("No default warehouse resolved for order creation: {}", e.getMessage());
                }
            }

            if (order.getOrderStatus() == null) {
                order.setOrderStatus("DRAFT");
            }

            diagnosticPhase = "validate_table_available";
            validateTableAvailableForNewOrder(order);

            diagnosticPhase = "assign_order_number";
            assignOrderNumber(order);

            diagnosticPhase = "prepare_credit_customer";
            prepareCreditCustomer(order, Boolean.TRUE.equals(order.getIsCredit()));

            diagnosticPhase = "prepare_order_lines";
            // Ensure bidirectional mapping
            if (order.getLines() != null) {
                order.getLines().forEach(line -> line.setOrder(order));
            }

            diagnosticPhase = "hydrate_order_inputs";
            hydrateOrderLines(order);
            recalculateOrderTotals(order);
            prepareCustomerFields(order);

            diagnosticPhase = "validate_gst_fields";
            validateGstFields(order);

            diagnosticPhase = "validate_non_stock_sales";
            validateNonStockSalesPolicy(order);

            diagnosticPhase = "save_order";
            Order saved = orderRepository.save(order);

            diagnosticPhase = "link_customers";
            linkCustomersToSavedOrder(saved);

            // Copy transient payment fields from request order object to saved entity
            saved.setRoundOffAmount(order.getRoundOffAmount());
            saved.setAmountPaid(order.getAmountPaid());
            saved.setPaymentSplits(order.getPaymentSplits());
            saved.setRedeemPoints(order.getRedeemPoints());
            saved.setLoyaltyAmount(order.getLoyaltyAmount());
            saved.setWarnings(order.getWarnings());
            saved.setConfirmStockWarning(order.getConfirmStockWarning());

            diagnosticPhase = "generate_invoice";
            if (shouldGenerateInvoice(saved)) {
                generateInvoice(saved, null, requestedInvoiceNo);
            }

            diagnosticPhase = "post_financials";
            // Resolve payment method safely
            String paymentMethod = order.getPaymentMethod();
            if (paymentMethod == null || paymentMethod.isBlank()) {
                paymentMethod = saved.getPaymentMethod();
            }
            if (paymentMethod == null || paymentMethod.isBlank()) {
                paymentMethod = "CASH";
            }
            boolean isCredit = Boolean.TRUE.equals(saved.getIsCredit()) || "CREDIT".equalsIgnoreCase(paymentMethod);

            if (saved.getOrderType() == OrderType.PURCHASE) {
                if (!"DRAFT".equalsIgnoreCase(saved.getOrderStatus()) && !isCredit) {
                    generatePayment(saved, paymentMethod, requestedPaymentNo);
                }
                if ("COMPLETED".equalsIgnoreCase(saved.getOrderStatus())) {
                    processInventoryForOrder(saved);
                }
            } else {
                // SALE: deduct stock immediately on order creation (kitchen orders, counter orders)
                // The idempotency guard in deductStockForSale prevents duplicate deductions
                if (!"CANCELLED".equalsIgnoreCase(saved.getOrderStatus())) {
                    deductStockForSale(saved);
                }
                // Sales
                if ("COMPLETED".equalsIgnoreCase(saved.getOrderStatus())
                        && "PAID".equalsIgnoreCase(saved.getPaymentStatus())) {
                    String salePaymentMethod = saved.getReference() != null ? saved.getReference() : "CASH";
                    // Convert transient CreateOrderRequest.PaymentSplitRequest to
                    // OrderSettleRequest.PaymentSplitRequest
                    List<OrderSettleRequest.PaymentSplitRequest> settlePaymentSplits = null;
                    if (order.getPaymentSplits() != null && !order.getPaymentSplits().isEmpty()) {
                        settlePaymentSplits = order.getPaymentSplits().stream()
                                .filter(java.util.Objects::nonNull)
                                .map(s -> {
                                    OrderSettleRequest.PaymentSplitRequest sp = new OrderSettleRequest.PaymentSplitRequest();
                                    sp.setPaymentMethod(s.getPaymentMethod());
                                    sp.setAmount(s.getAmount());
                                    sp.setReferenceNo(s.getReferenceNo());
                                    return sp;
                                })
                                .collect(Collectors.toList());
                    }
                    BigDecimal effectiveAmountPaid = order.getAmountPaid() != null ? order.getAmountPaid()
                            : saved.getGrandTotal();
                    BigDecimal effectiveRoundOff = order.getRoundOffAmount() != null ? order.getRoundOffAmount()
                            : BigDecimal.ZERO;
                    generatePayment(saved, salePaymentMethod, requestedPaymentNo, effectiveAmountPaid, null,
                            null, null, settlePaymentSplits, effectiveRoundOff);
                    accountingPostingService.postSaleCogs(saved);
                } else if (isCompletedCreditSale(saved)) {
                    accountingPostingService.postSaleCogs(saved);
                }

                // Process loyalty redemption on order creation if specified
                if (order.getRedeemPoints() != null && order.getRedeemPoints() > 0) {
                    UUID custId = saved.getCustomerId();
                    if (custId == null && saved.getCustomers() != null && !saved.getCustomers().isEmpty()) {
                        custId = saved.getCustomers().get(0).getId();
                    }
                    // Failure throws BusinessException: the whole order rolls back and the POS shows the reason.
                    applyLoyaltyRedemption(saved, custId, order.getRedeemPoints(), order.getLoyaltyAmount(),
                            paymentMethod);
                } else if (isPositive(order.getLoyaltyAmount())) {
                    throw new BusinessException("A loyalty discount was applied without redeeming any points.");
                }
            }

            diagnosticPhase = "handle_table_status";
            if (saved.getTableId() != null) {
                findTenantTableForOrder(saved.getTableId(), saved.getOrgId())
                        .ifPresent(table -> orderTableService.registerPrimary(saved, table));
            }
            // Joined tables are linked in this same transaction: any failure rolls the order back too.
            for (UUID additionalTableId : additionalTableIds) {
                orderTableService.linkTable(saved, additionalTableId);
            }
            handleTableStatus(saved);

            Order hydrated = hydrateOrder(saved);
            hydrated.setSkipAutoPrintKinds(order.getSkipAutoPrintKinds());
            hydrated.setInvoicePdfBase64(order.getInvoicePdfBase64());
            enqueueCloudPrintJobs(hydrated);
            if ("COMPLETED".equalsIgnoreCase(saved.getOrderStatus())
                    && "PAID".equalsIgnoreCase(saved.getPaymentStatus())) {
                try {
                    if (whatsAppService != null && Boolean.TRUE.equals(order.getDeferWhatsAppDispatch())) {
                        whatsAppService.reserveForClientDispatch(hydrated.getId());
                    } else if (whatsAppService != null && (hydrated.getInvoicePdfBase64() != null || hydrated.getSourceLocalRef() == null)) {
                        whatsAppService.sendOrderSettledBillAsync(hydrated);
                    }
                } catch (Exception ex) {
                    log.warn("Failed to dispatch WhatsApp bill for direct settled order {}", hydrated.getId(), ex);
                }
            }
            logCreditOrderCreateSuccess(logCreditDiagnostics, hydrated);

            return hydrated;
        } catch (RuntimeException ex) {
            logCreditOrderCreateFailure(logCreditDiagnostics, diagnosticPhase, order, ex);
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public Optional<Order> findBySourceOperationId(String sourceOperationId) {
        if (sourceOperationId == null || sourceOperationId.isBlank()) {
            return Optional.empty();
        }
        return orderRepository.findBySourceOperationIdAndClientId(sourceOperationId, TenantContext.getCurrentTenant())
                .map(this::hydrateOrder);
    }

    public com.restaurant.pos.order.dto.IdempotentCreateResult createOrderIdempotently(Order order) {
        if (order.getSourceLocalRef() != null && !order.getSourceLocalRef().isBlank()) {
            UUID clientId = order.getClientId() != null ? order.getClientId() : TenantContext.getCurrentTenant();
            order.setClientId(clientId);
            UUID resolvedOrgId = resolveOrderWriteOrgId(order);
            order.setOrgId(resolvedOrgId);

            Optional<Order> existing = orderRepository.findByClientIdAndOrgIdAndSourceLocalRefAndOrderStatusNot(
                    clientId, resolvedOrgId, order.getSourceLocalRef(), "VOID");

            if (existing.isPresent()) {
                Order existingOrder = existing.get();
                if (existingOrder.getRequestFingerprint() != null &&
                        !existingOrder.getRequestFingerprint().equals(order.getRequestFingerprint())) {
                    log.warn(
                            "Idempotency conflict (pre-check) | key={} | existingFingerprint={} | incomingFingerprint={}",
                            order.getSourceLocalRef(), existingOrder.getRequestFingerprint(),
                            order.getRequestFingerprint());
                    throw new com.restaurant.pos.common.exception.DuplicateResourceException(
                            "Idempotency conflict: a different request with the same key has already been processed.");
                }
                log.info("Idempotent create hit (pre-check) | sourceLocalRef={}", order.getSourceLocalRef());
                return new com.restaurant.pos.order.dto.IdempotentCreateResult(hydrateOrder(existingOrder), false);
            }

            try {
                Order saved = self().createOrder(order);
                return new com.restaurant.pos.order.dto.IdempotentCreateResult(saved, true);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                log.info("Data integrity violation on create, recovering... | sourceLocalRef={}",
                        order.getSourceLocalRef());
                Optional<Order> winner = orderRepository.findByClientIdAndOrgIdAndSourceLocalRefAndOrderStatusNot(
                        clientId, resolvedOrgId, order.getSourceLocalRef(), "VOID");
                if (winner.isPresent()) {
                    Order winnerOrder = winner.get();
                    if (winnerOrder.getRequestFingerprint() != null &&
                            !winnerOrder.getRequestFingerprint().equals(order.getRequestFingerprint())) {
                        throw new com.restaurant.pos.common.exception.DuplicateResourceException(
                                "Idempotency conflict: a different request with the same key has already been processed.");
                    }
                    log.info("Idempotent create hit (recovery) | sourceLocalRef={}", order.getSourceLocalRef());
                    return new com.restaurant.pos.order.dto.IdempotentCreateResult(hydrateOrder(winnerOrder), false);
                }
                throw e;
            }
        }

        Order saved = self().createOrder(order);
        return new com.restaurant.pos.order.dto.IdempotentCreateResult(saved, true);
    }

    private OrderService self() {
        return applicationContext.getBean(OrderService.class);
    }

    @Transactional(readOnly = true)
    public Order getOrderBySourceLocalRef(UUID clientId, UUID orgId, String sourceLocalRef) {
        if (sourceLocalRef == null || sourceLocalRef.isBlank()) {
            return null;
        }
        return orderRepository.findByClientIdAndOrgIdAndSourceLocalRefAndOrderStatusNot(
                clientId, orgId, sourceLocalRef, "VOID")
                .map(this::hydrateOrder)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public Order getOrderBySourceLocalRef(String sourceLocalRef) {
        if (sourceLocalRef == null || sourceLocalRef.isBlank()) {
            return null;
        }
        return orderRepository.findByClientIdAndOrgIdAndSourceLocalRefAndOrderStatusNot(
                TenantContext.getCurrentTenant(), TenantContext.getCurrentOrg(), sourceLocalRef, "VOID")
                .map(this::hydrateOrder)
                .orElse(null);
    }

    /**
     * Returns all revisions (current + all VOID predecessors) for the given order,
     * ordered from oldest to newest by revisionNumber.
     */
    @Transactional
    public java.util.List<Order> getOrderRevisions(UUID id) {
        UUID clientId = TenantContext.getCurrentTenant();
        Order current = orderRepository.findByIdAndClientId(id, clientId)
                .orElseThrow(() -> new com.restaurant.pos.common.exception.BusinessException("Order not found"));
        // Base orderNo is the part before the first _VOID_ suffix
        String baseOrderNo = current.getOrderNo();
        if (baseOrderNo != null && baseOrderNo.contains("_VOID_")) {
            baseOrderNo = baseOrderNo.substring(0, baseOrderNo.indexOf("_VOID_"));
        }
        String voidPrefix = baseOrderNo + "_VOID_%";
        List<Order> revisions = new java.util.ArrayList<>(orderRepository.findAllRevisionsByOrderNo(clientId, baseOrderNo, voidPrefix));

        // If revisions count is less than expected from revisionNumber (e.g. earlier revisions were created before snapshotting was added),
        // backfill and persist the missing predecessor snapshots so order history reflects full timeline.
        if (revisions.size() <= 1 && current.getRevisionNumber() != null && current.getRevisionNumber() > 0) {
            try {
                Order fullCurrent = orderRepository.findByIdWithLines(current.getId()).orElse(current);
                List<OrderLine> activeLines = fullCurrent.getLines() != null
                        ? fullCurrent.getLines().stream().filter(l -> l.getIsactive() == null || "Y".equalsIgnoreCase(l.getIsactive())).toList()
                        : List.of();

                // Group lines by createdAt to identify addition batches
                Map<LocalDateTime, List<OrderLine>> linesByTimestamp = new java.util.LinkedHashMap<>();
                for (OrderLine l : activeLines) {
                    LocalDateTime dt = l.getCreatedAt() != null ? l.getCreatedAt() : LocalDateTime.MIN;
                    linesByTimestamp.computeIfAbsent(dt, k -> new java.util.ArrayList<>()).add(l);
                }
                List<LocalDateTime> sortedTimes = new java.util.ArrayList<>(linesByTimestamp.keySet());
                sortedTimes.sort(java.util.Comparator.naturalOrder());

                int targetRevs = current.getRevisionNumber();
                for (int revIdx = 0; revIdx < targetRevs; revIdx++) {
                    String snapOrderNo = baseOrderNo + "_VOID_" + revIdx;
                    boolean exists = revisions.stream().anyMatch(r -> snapOrderNo.equalsIgnoreCase(r.getOrderNo()));
                    if (exists) {
                        continue;
                    }
                    Optional<Order> inDb = orderRepository.findByOrderNoAndClientId(snapOrderNo, clientId);
                    if (inDb.isPresent()) {
                        revisions.add(inDb.get());
                        continue;
                    }

                    Order snapshot = new Order();
                    snapshot.setId(UUID.randomUUID());
                    snapshot.setOrderNo(snapOrderNo);
                    snapshot.setOrderType(current.getOrderType() != null ? current.getOrderType() : OrderType.SALE);
                    snapshot.setOrderStatus("VOID");
                    snapshot.setDocStatus("VOID");
                    snapshot.setIsactive("N");
                    snapshot.setPaymentStatus(current.getPaymentStatus());
                    snapshot.setOrderSource(current.getOrderSource());
                    snapshot.setTerminalId(current.getTerminalId());
                    snapshot.setClientId(clientId);
                    snapshot.setOrgId(current.getOrgId());
                    snapshot.setOrderDate(current.getOrderDate());
                    snapshot.setCurrencyId(current.getCurrencyId());
                    snapshot.setCustomerId(current.getCustomerId());
                    snapshot.setCustomerName(current.getCustomerName());
                    snapshot.setCustomerPhone(current.getCustomerPhone());
                    snapshot.setDescription(current.getDescription());
                    snapshot.setRemarks(current.getRemarks());
                    snapshot.setReference(current.getReference());
                    snapshot.setFulfillmentType(current.getFulfillmentType());
                    snapshot.setIsStockDeducted(current.getIsStockDeducted());
                    snapshot.setRevisionNumber(revIdx);
                    snapshot.setOriginalOrderId(current.getOriginalOrderId() != null ? current.getOriginalOrderId() : current.getId());
                    snapshot.setCreatedBy(current.getCreatedBy());
                    snapshot.setUpdatedBy(current.getCreatedBy());

                    LocalDateTime snapTime = (revIdx < sortedTimes.size()) ? sortedTimes.get(revIdx) : current.getCreatedAt();
                    snapshot.setCreatedAt(snapTime != null ? snapTime : LocalDateTime.now(java.time.ZoneOffset.UTC));
                    snapshot.setUpdatedAt(snapTime != null ? snapTime : LocalDateTime.now(java.time.ZoneOffset.UTC));

                    // Determine the lines that belonged to this revision
                    List<OrderLine> revLines = new java.util.ArrayList<>();
                    if (sortedTimes.size() > 1) {
                        LocalDateTime cutoff = (revIdx < sortedTimes.size()) ? sortedTimes.get(revIdx) : sortedTimes.get(sortedTimes.size() - 1);
                        for (OrderLine l : activeLines) {
                            if (l.getCreatedAt() == null || !l.getCreatedAt().isAfter(cutoff)) {
                                revLines.add(l);
                            }
                        }
                    } else {
                        int count = Math.max(1, (revIdx + 1) * activeLines.size() / (targetRevs + 1));
                        revLines = activeLines.subList(0, Math.min(count, activeLines.size()));
                    }

                    BigDecimal revGross = BigDecimal.ZERO;
                    BigDecimal revTax = BigDecimal.ZERO;
                    BigDecimal revTotal = BigDecimal.ZERO;

                    for (OrderLine line : revLines) {
                        OrderLine snapLine = OrderLine.builder()
                                .id(UUID.randomUUID())
                                .order(snapshot)
                                .productId(line.getProductId())
                                .variantId(line.getVariantId())
                                .productName(line.getProductName())
                                .categoryName(line.getCategoryName())
                                .isPackagedGood(line.getIsPackagedGood())
                                .quantity(line.getQuantity())
                                .unitOfMeasure(line.getUnitOfMeasure())
                                .uomPrecision(line.getUomPrecision())
                                .unitPrice(line.getUnitPrice())
                                .taxRate(line.getTaxRate())
                                .taxAmount(line.getTaxAmount())
                                .discountAmount(line.getDiscountAmount())
                                .lineTotal(line.getLineTotal())
                                .grossLineAmount(line.getGrossLineAmount())
                                .unitPriceExTax(line.getUnitPriceExTax())
                                .taxableAmount(line.getTaxableAmount())
                                .taxType(line.getTaxType())
                                .taxName(line.getTaxName())
                                .taxCode(line.getTaxCode())
                                .description(line.getDescription())
                                .isactive("Y")
                                .createdAt(line.getCreatedAt())
                                .updatedAt(line.getUpdatedAt())
                                .build();
                        snapshot.addLine(snapLine);

                        if (snapLine.getGrossLineAmount() != null) revGross = revGross.add(snapLine.getGrossLineAmount());
                        else if (snapLine.getLineTotal() != null) revGross = revGross.add(snapLine.getLineTotal());

                        if (snapLine.getTaxAmount() != null) revTax = revTax.add(snapLine.getTaxAmount());
                        if (snapLine.getLineTotal() != null) revTotal = revTotal.add(snapLine.getLineTotal());
                    }

                    snapshot.setGrossAmount(revGross);
                    snapshot.setTotalTaxAmount(revTax);
                    snapshot.setTotalAmount(revTotal);
                    snapshot.setGrandTotal(revTotal);

                    try {
                        orderRepository.saveAndFlush(snapshot);
                    } catch (Exception ex) {
                        log.warn("Could not persist synthesized revision snapshot {}: {}", snapOrderNo, ex.getMessage());
                    }
                    revisions.add(snapshot);
                }

                revisions.sort(java.util.Comparator.comparing(
                        (Order o) -> o.getRevisionNumber() != null ? o.getRevisionNumber() : 0)
                        .thenComparing(o -> o.getCreatedAt() != null ? o.getCreatedAt() : LocalDateTime.MIN));
            } catch (Exception e) {
                log.warn("Failed to backfill missing order revisions for {}: {}", baseOrderNo, e.getMessage());
            }
        }

        return revisions.stream().map(this::hydrateOrder).toList();
    }

    private boolean isDiscountOnlyUpdate(Order oldOrder, Order updates) {
        if ("PAID".equalsIgnoreCase(oldOrder.getPaymentStatus())
                || "COMPLETED".equalsIgnoreCase(oldOrder.getOrderStatus())
                || "VOID".equalsIgnoreCase(oldOrder.getOrderStatus())) {
            return false;
        }
        if (updates.getLines() == null || updates.getLines().isEmpty()) {
            return true;
        }

        List<OrderLine> oldActiveLines = oldOrder.getLines() == null ? new java.util.ArrayList<>()
                : oldOrder.getLines().stream()
                        .filter(ol -> "Y".equalsIgnoreCase(ol.getIsactive()))
                        .toList();
        List<OrderLine> newActiveLines = updates.getLines().stream()
                .filter(ol -> "Y".equalsIgnoreCase(ol.getIsactive()))
                .toList();

        if (oldActiveLines.size() != newActiveLines.size()) {
            return false;
        }

        for (OrderLine upLine : newActiveLines) {
            OrderLine match = oldActiveLines.stream()
                    .filter(ol -> (upLine.getId() != null && Objects.equals(ol.getId(), upLine.getId()))
                            || (Objects.equals(ol.getProductId(), upLine.getProductId())
                                    && Objects.equals(ol.getVariantId(), upLine.getVariantId())))
                    .findFirst()
                    .orElse(null);
            if (match == null) {
                return false;
            }
            if (upLine.getQuantity() != null && match.getQuantity() != null
                    && upLine.getQuantity().compareTo(match.getQuantity()) != 0) {
                return false;
            }
            if (upLine.getUnitPrice() != null && match.getUnitPrice() != null
                    && upLine.getUnitPrice().compareTo(match.getUnitPrice()) != 0) {
                return false;
            }
        }

        if (updates.getTableId() != null && !Objects.equals(oldOrder.getTableId(), updates.getTableId())) {
            return false;
        }
        return true;
    }

    @Transactional
    public Order updateOrder(UUID id, Order updates) {
        Order oldOrder = getOrder(id);
        rejectMergedOrder(oldOrder, "update");

        if (isDiscountOnlyUpdate(oldOrder, updates)) {
            if (updates.getOrderStatus() != null)
                oldOrder.setOrderStatus(updates.getOrderStatus());
            if (updates.getPaymentStatus() != null)
                oldOrder.setPaymentStatus(updates.getPaymentStatus());
            if (updates.getIsCredit() != null)
                oldOrder.setIsCredit(updates.getIsCredit());
            if (updates.getCreditCustomerId() != null)
                oldOrder.setCreditCustomerId(updates.getCreditCustomerId());
            if (updates.getCustomerId() != null && !updates.getCustomerId().equals(oldOrder.getCustomerId())) {
                // Different customer: clear previous name/phone so they aren't carried over.
                oldOrder.setCustomerName(null);
                oldOrder.setCustomerPhone(null);
            }
            if (updates.getCustomerId() != null)
                oldOrder.setCustomerId(updates.getCustomerId());
            if (updates.getCustomerName() != null)
                oldOrder.setCustomerName(updates.getCustomerName());
            if (updates.getCustomerPhone() != null)
                oldOrder.setCustomerPhone(updates.getCustomerPhone());
            if (updates.getCustomerIds() != null)
                oldOrder.setCustomerIds(updates.getCustomerIds());
            if (updates.getPaymentMethod() != null)
                oldOrder.setPaymentMethod(updates.getPaymentMethod());
            if (updates.getReference() != null)
                oldOrder.setReference(updates.getReference());
            if (updates.getDescription() != null)
                oldOrder.setDescription(updates.getDescription());
            if (updates.getOrderDiscountType() != null)
                oldOrder.setOrderDiscountType(updates.getOrderDiscountType());
            if (updates.getOrderDiscountValue() != null)
                oldOrder.setOrderDiscountValue(updates.getOrderDiscountValue());
            if (updates.getDiscountSource() != null)
                oldOrder.setDiscountSource(updates.getDiscountSource());
            if (updates.getDiscountCalculationVersion() != null)
                oldOrder.setDiscountCalculationVersion(updates.getDiscountCalculationVersion());
            if (updates.getRoundOffAmount() != null)
                oldOrder.setRoundOffAmount(updates.getRoundOffAmount());
            if (updates.getRoundOffMode() != null)
                oldOrder.setRoundOffMode(updates.getRoundOffMode());
            if (updates.getOrderDate() != null)
                oldOrder.setOrderDate(updates.getOrderDate());

            if (updates.getLines() != null) {
                for (OrderLine upLine : updates.getLines()) {
                    OrderLine match = oldOrder.getLines().stream()
                            .filter(ol -> (upLine.getId() != null && Objects.equals(ol.getId(), upLine.getId()))
                                    || (Objects.equals(ol.getProductId(), upLine.getProductId())
                                            && Objects.equals(ol.getVariantId(), upLine.getVariantId())))
                            .findFirst()
                            .orElse(null);
                    if (match != null) {
                        if (upLine.getDiscountAmount() != null)
                            match.setDiscountAmount(upLine.getDiscountAmount());
                        // Maintain mutual exclusivity between amount and percent — mirrors
                        // the same logic in recalculateOrderTotals so that switching from
                        // an AMOUNT discount to a PERCENT discount (or vice versa) never
                        // leaves a stale value in the other field that would mislead
                        // resolveLineDiscountType/resolveLineDiscountValue.
                        if (upLine.getManualDiscountPercent() != null) {
                            match.setManualDiscountPercent(upLine.getManualDiscountPercent());
                            match.setManualDiscountAmount(null); // clear stale amount
                        } else if (upLine.getManualDiscountAmount() != null) {
                            match.setManualDiscountAmount(upLine.getManualDiscountAmount());
                            match.setManualDiscountPercent(null); // clear stale percent
                        }
                        if (upLine.getAllocatedOrderDiscount() != null)
                            match.setAllocatedOrderDiscount(upLine.getAllocatedOrderDiscount());
                        if (upLine.getTaxAmount() != null)
                            match.setTaxAmount(upLine.getTaxAmount());
                        if (upLine.getLineTotal() != null)
                            match.setLineTotal(upLine.getLineTotal());
                        if (upLine.getGrossLineAmount() != null)
                            match.setGrossLineAmount(upLine.getGrossLineAmount());
                        if (upLine.getUnitPriceExTax() != null)
                            match.setUnitPriceExTax(upLine.getUnitPriceExTax());
                        if (match.getUnitPriceExTax() == null)
                            match.setUnitPriceExTax(upLine.getUnitPriceExTax());
                        if (upLine.getTaxableAmount() != null)
                            match.setTaxableAmount(upLine.getTaxableAmount());
                        if (upLine.getTaxType() != null)
                            match.setTaxType(upLine.getTaxType());
                        if (upLine.getTaxSnapshotRate() != null)
                            match.setTaxSnapshotRate(upLine.getTaxSnapshotRate());
                        if (upLine.getTaxCode() != null)
                            match.setTaxCode(upLine.getTaxCode());
                        if (upLine.getTaxName() != null)
                            match.setTaxName(upLine.getTaxName());
                    }
                }
            }

            hydrateOrderLines(oldOrder);
            recalculateOrderTotals(oldOrder);
            prepareCreditCustomer(oldOrder, Boolean.TRUE.equals(oldOrder.getIsCredit()));
            prepareCustomerFields(oldOrder);

            Order saved = orderRepository.saveAndFlush(oldOrder);
            linkCustomersToSavedOrder(saved);

            List<Invoice> existingInvoices = invoiceRepository.findByOrderId(saved.getId());
            for (Invoice existingInv : existingInvoices) {
                if (!"VOID".equalsIgnoreCase(existingInv.getStatus())) {
                    applyOrderTotalsToInvoice(existingInv, saved);

                    if (existingInv.getLines() != null) {
                        for (InvoiceLine invLine : existingInv.getLines()) {
                            OrderLine ol = saved.getLines().stream()
                                    .filter(l -> Objects.equals(l.getProductId(), invLine.getProductId())
                                            && Objects.equals(l.getVariantId(), invLine.getVariantId()))
                                    .findFirst()
                                    .orElse(null);
                            if (ol != null) {
                                copyLineAmounts(ol, invLine);
                            }
                        }
                    }

                    invoiceRepository.save(existingInv);
                    accountingPostingService.replaceInvoiceJournal(saved, existingInv,
                            "Invoice amount corrected after discount/roundoff update");
                }
            }

            if ("PAID".equalsIgnoreCase(saved.getPaymentStatus())) {
                List<Payment> existingPayments = paymentRepository.findByOrderId(saved.getId());
                if (!existingPayments.isEmpty()) {
                    for (Payment existingPay : existingPayments) {
                        if (!"VOID".equalsIgnoreCase(existingPay.getDocStatus())) {
                            existingPay.setAmountPaid(saved.getGrandTotal());
                            existingPay.setInvoiceTotal(saved.getGrandTotal());
                            existingPay.setRoundOffAmount(saved.getRoundOffAmount());
                            paymentRepository.save(existingPay);
                            accountingPostingService.reversePayment(existingPay,
                                    "Payment amount corrected after discount/roundoff update");
                            accountingPostingService.postPayment(saved, existingPay);
                        }
                    }
                } else {
                    String salePaymentMethod = saved.getReference() != null ? saved.getReference() : "CASH";
                    generatePayment(saved, salePaymentMethod, null);
                }
            }

            return hydrateOrder(saved);
        }

        // 1. Create a deep copy of the old order as a VOID record
        boolean oldWasSettledSale = isSaleOrder(oldOrder)
                && ("COMPLETED".equalsIgnoreCase(oldOrder.getOrderStatus()) || "PAID".equalsIgnoreCase(oldOrder.getPaymentStatus()));
        boolean oldWasCompletedPurchase = oldOrder.getOrderType() == OrderType.PURCHASE
                && "COMPLETED".equalsIgnoreCase(oldOrder.getOrderStatus());

        String originalOrderNo = oldOrder.getOrderNo();
        UUID oldTableId = oldOrder.getTableId();
        oldOrder.setOrderNo(
                originalOrderNo + "_VOID_" + (oldOrder.getRevisionNumber() != null ? oldOrder.getRevisionNumber() : 0));
        if (oldOrder.getSourceOperationId() != null) {
            oldOrder.setSourceOperationId(
                    oldOrder.getSourceOperationId() + "_VOID_"
                            + (oldOrder.getRevisionNumber() != null ? oldOrder.getRevisionNumber() : 0));
        }
        oldOrder.setOrderStatus("VOID");
        oldOrder.setIsactive("N");
        oldOrder.setTableId(null);
        oldOrder.setTableNumber(null);
        orderRepository.saveAndFlush(oldOrder);

        // Reverse stock of old order if it was settled/completed
        if (oldWasSettledSale) {
            restoreStockForSale(oldOrder);
        } else if (oldWasCompletedPurchase) {
            reverseStockIntakeForPurchase(oldOrder);
        }

        // 2. VOID the linked invoice
        List<UUID> oldInvoiceIdList = new java.util.ArrayList<>();
        String originalInvoiceNo = null;
        Integer originalDailyBillNo = null;
        for (Invoice inv : invoiceRepository.findByOrderId(id)) {
            oldInvoiceIdList.add(inv.getId());
            if (originalInvoiceNo == null && inv.getInvoiceNo() != null) {
                String rawNo = inv.getInvoiceNo();
                originalInvoiceNo = rawNo.contains("_VOID_") ? rawNo.substring(0, rawNo.indexOf("_VOID_")) : rawNo;
            }
            if (originalDailyBillNo == null && inv.getDailyBillNo() != null && inv.getDailyBillNo() > 0) {
                originalDailyBillNo = inv.getDailyBillNo();
            }
            accountingPostingService.reverseInvoice(inv, "Order revised");
            inv.setInvoiceNo(inv.getInvoiceNo() + "_VOID_"
                    + (oldOrder.getRevisionNumber() != null ? oldOrder.getRevisionNumber() : 0));
            inv.setStatus("VOID");
            invoiceRepository.saveAndFlush(inv);
        }

        if (originalDailyBillNo == null && oldOrder.getDailyBillNo() != null && oldOrder.getDailyBillNo() > 0) {
            originalDailyBillNo = oldOrder.getDailyBillNo();
        }
        if (originalDailyBillNo == null && updates.getDailyBillNo() != null && updates.getDailyBillNo() > 0) {
            originalDailyBillNo = updates.getDailyBillNo();
        }
        if (originalDailyBillNo == null && oldOrder.getOriginalOrderId() != null) {
            List<Invoice> prevInvs = invoiceRepository.findByOrderId(oldOrder.getOriginalOrderId());
            for (Invoice prevInv : prevInvs) {
                if (prevInv.getDailyBillNo() != null && prevInv.getDailyBillNo() > 0) {
                    originalDailyBillNo = prevInv.getDailyBillNo();
                    break;
                }
            }
        }

        List<Payment> oldPayments = new java.util.ArrayList<>();
        String originalPaymentNo = null;
        for (Payment payment : paymentRepository.findByOrderId(id)) {
            oldPayments.add(payment);
            if (originalPaymentNo == null) {
                originalPaymentNo = payment.getReferenceNo();
            }
            accountingPostingService.reversePayment(payment, "Order revised");
            payment.setReferenceNo((payment.getReferenceNo() != null ? payment.getReferenceNo() : "PAYMENT")
                    + "_VOID_" + (oldOrder.getRevisionNumber() != null ? oldOrder.getRevisionNumber() : 0));
            payment.setDocStatus("VOID");
            payment.setIsactive("N");
            paymentRepository.saveAndFlush(payment);
        }

        // 3. Create the correct entity subtype to preserve the JPA discriminator value.
        // Using Order.builder().build() always creates the base Order class
        // (@DiscriminatorValue("SALE")),
        // which would corrupt Purchase/Expense orders in the database.
        Order newOrder;
        OrderType preservedType = oldOrder.getOrderType();
        if (preservedType == OrderType.PURCHASE) {
            newOrder = new com.restaurant.pos.purchase.domain.PurchaseOrder();
        } else {
            newOrder = new Order();
        }

        // Copy core identification
        newOrder.setId(UUID.randomUUID());
        newOrder.setOrderNo(originalOrderNo);
        newOrder.setOrderType(oldOrder.getOrderType());
        newOrder.setTerminalId(oldOrder.getTerminalId());
        newOrder.setOrderSource(oldOrder.getOrderSource());
        newOrder.setOriginalOrderId(oldOrder.getId());
        newOrder.setRevisionNumber((oldOrder.getRevisionNumber() != null ? oldOrder.getRevisionNumber() : 0) + 1);
        newOrder.setDailyBillNo(originalDailyBillNo);
        newOrder.setInvoiceNo(originalInvoiceNo);

        newOrder.setSourceDeviceId(oldOrder.getSourceDeviceId());
        newOrder.setSourceTerminalId(oldOrder.getSourceTerminalId());
        newOrder.setSourceOperationId(oldOrder.getSourceOperationId());
        newOrder.setSourceOfflineId(oldOrder.getSourceOfflineId());
        newOrder.setSourceLocalRef(oldOrder.getSourceLocalRef());
        newOrder.setOfflineCreatedAt(oldOrder.getOfflineCreatedAt());
        newOrder.setSyncOrigin(oldOrder.getSyncOrigin());

        // Status
        newOrder.setOrderStatus(
                updates.getOrderStatus() != null ? updates.getOrderStatus() : oldOrder.getOrderStatus());
        newOrder.setPaymentStatus(
                updates.getPaymentStatus() != null ? updates.getPaymentStatus() : oldOrder.getPaymentStatus());

        // Parties & references (merge from updates, fallback to old)
        newOrder.setVendorId(updates.getVendorId() != null ? updates.getVendorId() : oldOrder.getVendorId());
        newOrder.setCustomerId(updates.getCustomerId() != null ? updates.getCustomerId() : oldOrder.getCustomerId());
        newOrder.setIsCredit(updates.getIsCredit() != null ? updates.getIsCredit() : oldOrder.getIsCredit());
        newOrder.setCreditCustomerId(
                updates.getCreditCustomerId() != null ? updates.getCreditCustomerId() : oldOrder.getCreditCustomerId());
        // If the customer changed, never inherit the previous customer's name/phone.
        boolean customerSwitched = updates.getCustomerId() != null
                && !updates.getCustomerId().equals(oldOrder.getCustomerId());
        newOrder.setCustomerName(
                updates.getCustomerName() != null ? updates.getCustomerName()
                        : (customerSwitched ? null : oldOrder.getCustomerName()));
        newOrder.setCustomerPhone(
                updates.getCustomerPhone() != null ? updates.getCustomerPhone()
                        : (customerSwitched ? null : oldOrder.getCustomerPhone()));
        newOrder.setCustomerIds(
                updates.getCustomerIds() != null ? updates.getCustomerIds() : oldOrder.getCustomerIds());
        newOrder.setWarehouseId(
                updates.getWarehouseId() != null ? updates.getWarehouseId() : oldOrder.getWarehouseId());
        newOrder.setPricelistId(
                updates.getPricelistId() != null ? updates.getPricelistId() : oldOrder.getPricelistId());
        newOrder.setCurrencyId(updates.getCurrencyId() != null ? updates.getCurrencyId() : oldOrder.getCurrencyId());
        newOrder.setPaymentMethod(
                updates.getPaymentMethod() != null ? updates.getPaymentMethod() : oldOrder.getPaymentMethod());
        newOrder.setReference(updates.getReference() != null ? updates.getReference() : oldOrder.getReference());

        // Dates & addresses
        newOrder.setOrderDate(updates.getOrderDate() != null ? updates.getOrderDate() : oldOrder.getOrderDate());
        newOrder.setFulfillmentType(
                updates.getFulfillmentType() != null ? updates.getFulfillmentType() : oldOrder.getFulfillmentType());
        newOrder.setTableNumber(updates.getTableNumber());
        newOrder.setTableId(updates.getTableId());

        // Financial totals
        newOrder.setTotalAmount(
                updates.getTotalAmount() != null ? updates.getTotalAmount() : oldOrder.getTotalAmount());
        newOrder.setTotalTaxAmount(
                updates.getTotalTaxAmount() != null ? updates.getTotalTaxAmount() : oldOrder.getTotalTaxAmount());
        newOrder.setTotalDiscountAmount(updates.getTotalDiscountAmount() != null ? updates.getTotalDiscountAmount()
                : oldOrder.getTotalDiscountAmount());
        newOrder.setGrandTotal(updates.getGrandTotal() != null ? updates.getGrandTotal() : oldOrder.getGrandTotal());
        newOrder.setRoundOffAmount(
                updates.getRoundOffAmount() != null ? updates.getRoundOffAmount() : oldOrder.getRoundOffAmount());
        newOrder.setGrossAmount(
                updates.getGrossAmount() != null ? updates.getGrossAmount() : oldOrder.getGrossAmount());
        newOrder.setOrderDiscountType(
                updates.getOrderDiscountType() != null ? updates.getOrderDiscountType()
                        : oldOrder.getOrderDiscountType());
        newOrder.setOrderDiscountValue(
                updates.getOrderDiscountValue() != null ? updates.getOrderDiscountValue()
                        : oldOrder.getOrderDiscountValue());
        newOrder.setDiscountSource(
                updates.getDiscountSource() != null ? updates.getDiscountSource() : oldOrder.getDiscountSource());
        newOrder.setDiscountCalculationVersion(
                updates.getDiscountCalculationVersion() != null ? updates.getDiscountCalculationVersion()
                        : oldOrder.getDiscountCalculationVersion());
        newOrder.setDescription(
                updates.getDescription() != null ? updates.getDescription() : oldOrder.getDescription());
        newOrder.setSkipAutoPrintKinds(updates.getSkipAutoPrintKinds());
        if (updates.getConfirmStockWarning() != null) {
            newOrder.setConfirmStockWarning(updates.getConfirmStockWarning());
        }

        // Tenant fields
        newOrder.setClientId(oldOrder.getClientId());
        newOrder.setOrgId(oldOrder.getOrgId());

        // Lines — from the request payload (or fall back to old lines)
        if (updates.getLines() != null && !updates.getLines().isEmpty()) {
            updates.getLines().forEach(newOrder::addLine);
        } else if (oldOrder.getLines() != null && !oldOrder.getLines().isEmpty()) {
            // Copy lines from old order when updates don't include them
            for (com.restaurant.pos.order.domain.OrderLine oldLine : oldOrder.getLines()) {
                com.restaurant.pos.order.domain.OrderLine copy = new com.restaurant.pos.order.domain.OrderLine();
                copy.setProductId(oldLine.getProductId());
                copy.setVariantId(oldLine.getVariantId());
                copy.setProductName(oldLine.getProductName());
                copy.setCategoryName(oldLine.getCategoryName());
                copy.setIsPackagedGood(oldLine.getIsPackagedGood());
                copy.setQuantity(oldLine.getQuantity());
                copy.setUnitOfMeasure(oldLine.getUnitOfMeasure());
                copy.setUnitPrice(oldLine.getUnitPrice());
                copy.setTaxRate(oldLine.getTaxRate());
                copy.setTaxAmount(oldLine.getTaxAmount());
                copy.setDiscountAmount(oldLine.getDiscountAmount());
                copy.setLineTotal(oldLine.getLineTotal());
                // ─── GST Enrichment Fields (V1_110) ───────────────────────────────────
                // Must be copied to preserve correct tax-exclusive discount calculation
                // in AccountingService.calculateTaxExclusiveDiscount. Without these,
                // settled kitchen orders report inflated gross sales and wrong discounts.
                copy.setGrossLineAmount(oldLine.getGrossLineAmount());
                copy.setUnitPriceExTax(oldLine.getUnitPriceExTax());
                copy.setTaxableAmount(oldLine.getTaxableAmount());
                copy.setTaxType(oldLine.getTaxType());
                copy.setTaxSnapshotRate(oldLine.getTaxSnapshotRate());
                copy.setTaxCode(oldLine.getTaxCode());
                copy.setTaxName(oldLine.getTaxName());
                copy.setManualDiscountAmount(oldLine.getManualDiscountAmount());
                copy.setManualDiscountPercent(oldLine.getManualDiscountPercent());
                copy.setAllocatedOrderDiscount(oldLine.getAllocatedOrderDiscount());
                // Preserve transient client-generated line identity for stable recalculation
                // mapping
                copy.setClientLineId(oldLine.getClientLineId());
                // ──────────────────────────────────────────────────────────────────────
                newOrder.addLine(copy);
            }
        }
        hydrateOrderLines(newOrder);
        recalculateOrderTotals(newOrder);
        prepareCreditCustomer(newOrder, Boolean.TRUE.equals(newOrder.getIsCredit()));
        prepareCustomerFields(newOrder);
        validateGstFields(newOrder);
        validateNonStockSalesPolicy(newOrder);

        // SNAPSHOT the old order's lines BEFORE saving the new order,
        // because saveAndFlush will merge and mutate the OrderLine entities in the DB,
        // which would cause oldOrder.getLines() to reflect the new state.
        Order oldOrderSnapshot = new Order();
        if (oldOrder.getLines() != null) {
            for (com.restaurant.pos.order.domain.OrderLine oldLine : oldOrder.getLines()) {
                com.restaurant.pos.order.domain.OrderLine copy = new com.restaurant.pos.order.domain.OrderLine();
                copy.setProductId(oldLine.getProductId());
                copy.setVariantId(oldLine.getVariantId());
                copy.setProductName(oldLine.getProductName());
                copy.setCategoryName(oldLine.getCategoryName());
                copy.setIsPackagedGood(oldLine.getIsPackagedGood());
                copy.setQuantity(oldLine.getQuantity());
                copy.setUnitOfMeasure(oldLine.getUnitOfMeasure());
                copy.setUnitPrice(oldLine.getUnitPrice());
                copy.setTaxRate(oldLine.getTaxRate());
                copy.setTaxAmount(oldLine.getTaxAmount());
                copy.setDiscountAmount(oldLine.getDiscountAmount());
                copy.setLineTotal(oldLine.getLineTotal());
                oldOrderSnapshot.addLine(copy);
            }
        }

        List<com.restaurant.pos.order.domain.OrderLine> addedLines = new java.util.ArrayList<>();
        List<com.restaurant.pos.order.domain.OrderLine> removedLines = new java.util.ArrayList<>();
        calculateKotDelta(oldOrderSnapshot, newOrder, addedLines, removedLines);

        Order saved = orderRepository.saveAndFlush(newOrder);
        linkCustomersToSavedOrder(saved);

        saved.setRoundOffAmount(newOrder.getRoundOffAmount());

        // 4. Generate new ERP documents (Invoice/Payment)
        UUID oldInvId = oldInvoiceIdList.isEmpty() ? null : oldInvoiceIdList.get(0);
        if (shouldGenerateInvoice(saved)) {
            generateInvoice(saved, oldInvId, originalInvoiceNo, originalDailyBillNo);
        }
        // Resolve payment method safely
        String paymentMethod = newOrder.getPaymentMethod();
        if (paymentMethod == null || paymentMethod.isBlank()) {
            paymentMethod = saved.getPaymentMethod();
        }
        if (paymentMethod == null || paymentMethod.isBlank()) {
            paymentMethod = "CASH";
        }
        boolean isCredit = Boolean.TRUE.equals(saved.getIsCredit()) || "CREDIT".equalsIgnoreCase(paymentMethod);

        if (saved.getOrderType() == OrderType.PURCHASE) {
            if (!"DRAFT".equalsIgnoreCase(saved.getOrderStatus()) && !isCredit) {
                generatePayment(saved, paymentMethod, originalPaymentNo);
            }
        } else {
            // Sales
            if ("PAID".equalsIgnoreCase(saved.getPaymentStatus())) {
                String salePaymentMethod = saved.getReference() != null ? saved.getReference() : "CASH";
                List<OrderSettleRequest.PaymentSplitRequest> paymentSplits = new java.util.ArrayList<>();
                if (oldPayments.size() > 1) {
                    BigDecimal oldPaymentsTotal = oldPayments.stream()
                            .map(Payment::getAmountPaid)
                            .filter(Objects::nonNull)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    BigDecimal newTotal = saved.getGrandTotal();
                    if (oldPaymentsTotal.compareTo(BigDecimal.ZERO) > 0 && newTotal != null) {
                        BigDecimal ratio = newTotal.divide(oldPaymentsTotal, 10, RoundingMode.HALF_UP);
                        BigDecimal runningSum = BigDecimal.ZERO;
                        for (int i = 0; i < oldPayments.size(); i++) {
                            Payment oldPay = oldPayments.get(i);
                            BigDecimal newSplitAmt;
                            if (i == oldPayments.size() - 1) {
                                newSplitAmt = newTotal.subtract(runningSum);
                            } else {
                                newSplitAmt = oldPay.getAmountPaid().multiply(ratio).setScale(moneyScale(saved), RoundingMode.HALF_UP);
                                runningSum = runningSum.add(newSplitAmt);
                            }
                            OrderSettleRequest.PaymentSplitRequest req = new OrderSettleRequest.PaymentSplitRequest();
                            req.setPaymentMethod(oldPay.getPaymentMethod());
                            req.setAmount(newSplitAmt);
                            req.setReferenceNo(null);
                            paymentSplits.add(req);
                        }
                    }
                }

                if (!paymentSplits.isEmpty()) {
                    generatePayment(saved, "MIXED", originalPaymentNo, saved.getGrandTotal(), null, null, null,
                            paymentSplits);
                } else {
                    generatePayment(saved, salePaymentMethod, originalPaymentNo);
                }
                accountingPostingService.postSaleCogs(saved);
            } else if (isCompletedCreditSale(saved)) {
                accountingPostingService.postSaleCogs(saved);
            }
        }

        if (oldTableId != null && !oldTableId.equals(saved.getTableId())) {
            setTableStatus(oldTableId, "AVAILABLE", saved.getOrgId());
        }
        // A revision is a new order row: carry the table links over from the voided revision.
        orderTableService.transferLinks(oldOrder.getId(), saved);
        // A revision that is closed immediately releases its tables below, so skip the primary-row churn.
        if (saved.getTableId() != null && !closesTables(saved)) {
            findTenantTableForOrder(saved.getTableId(), saved.getOrgId())
                    .ifPresent(table -> orderTableService.replacePrimary(saved, table));
        }
        handleTableStatus(saved);

        // Inventory Hook: PURCHASE=add stock, SALE=deduct stock on creation
        if (saved.getOrderType() == OrderType.PURCHASE && "COMPLETED".equalsIgnoreCase(saved.getOrderStatus())) {
            processInventoryForOrder(saved);
        } else if (isSaleOrder(saved)
                && !"CANCELLED".equalsIgnoreCase(saved.getOrderStatus())) {
            deductStockForSale(saved);
        }

        Order hydrated = hydrateOrder(saved);
        hydrated.setSkipAutoPrintKinds(newOrder.getSkipAutoPrintKinds());
        enqueueCloudPrintJobs(hydrated, addedLines, removedLines);
        publishLoyaltyEventIfApplicable(hydrated);
        return hydrated;
    }

    private void validateStatusTransition(String from, String to) {
        String fromUpper = from == null ? "DRAFT" : from.toUpperCase();
        String toUpper = to == null ? "DRAFT" : to.toUpperCase();

        if (fromUpper.equals(toUpper)) {
            return;
        }

        if (FINANCIAL_STATUS_NAMES.contains(fromUpper)) {
            throw new BusinessException("Cannot modify status of a completed, billed, or cancelled order.");
        }

        if (FINANCIAL_STATUS_NAMES.contains(toUpper)) {
            throw new BusinessException("Status transition to '" + toUpper
                    + "' must go through dedicated command endpoints (/bill, /settle, /cancel, /complete-credit).");
        }

        Set<String> allowed = ALLOWED_OPERATIONAL_TRANSITIONS.get(fromUpper);
        if (allowed == null || !allowed.contains(toUpper)) {
            throw new BusinessException(
                    "Invalid order status transition from '" + fromUpper + "' to '" + toUpper + "'.");
        }
    }

    @Transactional
    @org.springframework.retry.annotation.Retryable(retryFor = {
            org.springframework.orm.ObjectOptimisticLockingFailureException.class }, maxAttempts = 3, backoff = @org.springframework.retry.annotation.Backoff(delay = 50))
    public Order updateOrderStatus(UUID id, String status, String paymentStatus, String description) {
        Order order = getOrder(id);
        rejectMergedOrder(order, "change the status of");
        String oldStatus = order.getOrderStatus();
        if (status != null && !status.equalsIgnoreCase(oldStatus)) {
            validateStatusTransition(oldStatus, status.toUpperCase());
            order.setOrderStatus(status);
        }
        if (paymentStatus != null)
            order.setPaymentStatus(paymentStatus);
        if (description != null)
            order.setDescription(description);
        prepareCreditCustomer(order, Boolean.TRUE.equals(order.getIsCredit()));

        if ("CONFIRMED".equalsIgnoreCase(status) && "PENDING".equalsIgnoreCase(oldStatus)
                && order.getCustomerId() == null) {
            registerCustomerForAcceptedDeliveryOrder(order);
        }

        if ("CONFIRMED".equalsIgnoreCase(status) && order.getTerminalId() == null) {
            UUID currentTerminalId = TenantContext.getCurrentTerminal();
            if (currentTerminalId != null) {
                order.setTerminalId(currentTerminalId);
                if (order.getSourceTerminalId() == null) {
                    order.setSourceTerminalId(currentTerminalId);
                }
            }
        }
        Order result = orderRepository.saveAndFlush(order);

        if (shouldGenerateInvoice(result)) {
            generateInvoice(result);
        }

        // Resolve payment method safely
        String paymentMethod = order.getPaymentMethod();
        if (paymentMethod == null || paymentMethod.isBlank()) {
            paymentMethod = result.getPaymentMethod();
        }
        if (paymentMethod == null || paymentMethod.isBlank()) {
            paymentMethod = "CASH";
        }
        boolean isCredit = Boolean.TRUE.equals(result.getIsCredit()) || "CREDIT".equalsIgnoreCase(paymentMethod);

        if (result.getOrderType() == OrderType.PURCHASE) {
            if (!"DRAFT".equalsIgnoreCase(result.getOrderStatus()) && !isCredit) {
                generatePayment(result, paymentMethod);
            }
        } else {
            // Sales
            if ("COMPLETED".equalsIgnoreCase(result.getOrderStatus())
                    && "PAID".equalsIgnoreCase(result.getPaymentStatus())) {
                String salePaymentMethod = result.getReference() != null ? result.getReference() : "CASH";
                generatePayment(result, salePaymentMethod);
                accountingPostingService.postSaleCogs(result);
            } else if (isCompletedCreditSale(result)) {
                accountingPostingService.postSaleCogs(result);
            }
        }

        handleTableStatus(result);

        if (result.getOrderType() == OrderType.PURCHASE && "COMPLETED".equalsIgnoreCase(result.getOrderStatus())) {
            processInventoryForOrder(result);
        } else if (isSaleOrder(result)
                && !"CANCELLED".equalsIgnoreCase(result.getOrderStatus())) {
            deductStockForSale(result);
        }
        Order hydrated = hydrateOrder(result);
        enqueueCloudPrintJobs(hydrated);
        publishOrderStatusUpdate(result);
        return hydrated;
    }

    private void registerCustomerForAcceptedDeliveryOrder(Order order) {
        String description = order.getDescription();
        if (description == null || description.isBlank()) {
            return;
        }

        String email = parseField(description, "email");
        String name = parseField(description, "name");
        String phone = parseField(description, "phone");
        String address = parseField(description, "address");

        String normalizedPhone = phone != null ? phone.trim().replaceAll("[\\s()\\-]", "") : null;
        if (normalizedPhone == null || normalizedPhone.isBlank()) {
            return;
        }

        UUID clientId = order.getClientId();
        java.util.Optional<Customer> existingOpt = customerRepository
                .findFirstByPhoneAndClientIdOrderByCreatedAtAsc(normalizedPhone, clientId);
        Customer customer;
        if (existingOpt.isPresent()) {
            customer = existingOpt.get();
            if ((customer.getName() == null || customer.getName().isBlank()) && name != null && !name.isBlank()) {
                customer.setName(name);
            }
            if ((customer.getEmail() == null || customer.getEmail().isBlank()) && email != null && !email.isBlank()) {
                customer.setEmail(email);
            }
            if ((customer.getAddress() == null || customer.getAddress().isBlank()) && address != null
                    && !address.isBlank()) {
                customer.setAddress(address);
            }
        } else {
            customer = Customer.builder()
                    .name(name == null || name.isBlank() ? "" : name)
                    .phone(normalizedPhone)
                    .email(email)
                    .address(address)
                    .customerCategory("REGULAR")
                    .orderLinks(new java.util.ArrayList<>())
                    .build();
            customer.setClientId(clientId);
            customer.setOrgId(null);
        }

        if (customer.getOrderLinks() == null) {
            customer.setOrderLinks(new java.util.ArrayList<>());
        }
        boolean alreadyLinked = customer.getOrderLinks().stream()
                .anyMatch(link -> java.util.Objects.equals(order.getId(), link.getOrderId()));
        if (!alreadyLinked) {
            customer.getOrderLinks().add(Customer.OrderLink.builder()
                    .orderId(order.getId())
                    .isPrimary(true)
                    .attachedAt(java.time.Instant.now().toString())
                    .build());
        }
        Customer savedCustomer = customerRepository.save(customer);
        order.setCustomerId(savedCustomer.getId());
    }

    private String parseField(String text, String field) {
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(field + ":(.*?)(?=\\s+\\w+:|$)");
        java.util.regex.Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return null;
    }

    @org.springframework.retry.annotation.Retryable(retryFor = {
            org.springframework.orm.ObjectOptimisticLockingFailureException.class }, maxAttempts = 3, backoff = @org.springframework.retry.annotation.Backoff(delay = 50))
    public Order updateOrderStatus(UUID id, String status) {
        return updateOrderStatus(id, status, null, null);
    }

    @org.springframework.retry.annotation.Retryable(retryFor = {
            org.springframework.orm.ObjectOptimisticLockingFailureException.class }, maxAttempts = 3, backoff = @org.springframework.retry.annotation.Backoff(delay = 50))
    public Order updateOrderStatus(UUID id, OrderStatus status, PaymentStatus paymentStatus, String description) {
        return updateOrderStatus(
                id,
                status != null ? status.name() : null,
                paymentStatus != null ? paymentStatus.name() : null,
                description);
    }

    @org.springframework.retry.annotation.Retryable(retryFor = {
            org.springframework.orm.ObjectOptimisticLockingFailureException.class }, maxAttempts = 3, backoff = @org.springframework.retry.annotation.Backoff(delay = 50))
    public Order updateOrderStatus(UUID id, OrderStatus status) {
        return updateOrderStatus(id, status, null, null);
    }

    @Transactional
    public Order billOrder(UUID id) {
        return billOrder(id, null);
    }

    @Transactional
    public Order billOrder(UUID id, List<String> skipAutoPrintKinds) {
        Order order = getOrder(id);
        ensureOrderCanChange(order, "bill");

        if (order.getOrderType() != OrderType.PURCHASE) {
            order.setOrderStatus("BILLED");
        }
        if (!"PAID".equalsIgnoreCase(order.getPaymentStatus())) {
            order.setPaymentStatus("PENDING");
        }

        Order saved = orderRepository.save(order);
        generateInvoice(saved);
        handleTableStatus(saved);
        Order hydrated = hydrateOrder(saved);
        hydrated.setSkipAutoPrintKinds(skipAutoPrintKinds);
        enqueueCloudPrintJobs(hydrated);
        return hydrated;
    }

    @Transactional
    public Order settleOrder(UUID id, OrderSettleRequest request) {
        Order order = getOrder(id);
        ensureOrderCanChange(order, "settle");

        OrderSettleRequest safeRequest = request == null ? new OrderSettleRequest() : request;
        if (safeRequest.getConfirmStockWarning() != null) {
            order.setConfirmStockWarning(safeRequest.getConfirmStockWarning());
        }
        String paymentMethod = normalizePaymentMethod(safeRequest.getPaymentMethod());
        if (hasExplicitPaymentSplits(safeRequest)) {
            paymentMethod = "MIXED";
        }

        if (safeRequest.getDiscountAmount() != null) {
            order.setOrderDiscountValue(BigDecimal.ZERO);
            recalculateOrderTotals(order);
            BigDecimal lineDiscountSum = order.getTotalDiscountAmount() != null ? order.getTotalDiscountAmount()
                    : BigDecimal.ZERO;

            BigDecimal requestedTotalDiscount = moneyValue(safeRequest.getDiscountAmount());
            BigDecimal orderDiscountValue = requestedTotalDiscount.subtract(lineDiscountSum).max(BigDecimal.ZERO);

            order.setOrderDiscountType("AMOUNT");
            order.setOrderDiscountValue(orderDiscountValue);
            order.setDiscountSource(com.restaurant.pos.order.domain.DiscountSource.MANUAL);
        }

        if (safeRequest.getLoyaltyAmount() != null) {
            order.setLoyaltyAmount(safeRequest.getLoyaltyAmount());
        }
        if (safeRequest.getRedeemPoints() != null) {
            order.setRedeemPoints(safeRequest.getRedeemPoints());
        }

        if (safeRequest.getRoundOffAmount() != null) {
            order.setRoundOffAmount(safeRequest.getRoundOffAmount());
        }
        if (safeRequest.getRoundOffMode() != null && !safeRequest.getRoundOffMode().isBlank()) {
            order.setRoundOffMode(safeRequest.getRoundOffMode());
        }

        recalculateOrderTotals(order);

        // Attach or update customer from settle request (e.g. kitchen/table orders settled from payment popup)
        boolean hasSettleCustomer = safeRequest.getCustomerId() != null
                || (safeRequest.getCustomerPhone() != null && !safeRequest.getCustomerPhone().isBlank())
                || (safeRequest.getCustomerName() != null && !safeRequest.getCustomerName().isBlank());
        if (hasSettleCustomer) {
            // Switching to a different customer: drop the previous customer's name/phone so a
            // stale phone is never used for the WhatsApp bill when the new customer has none.
            if (safeRequest.getCustomerId() != null && !safeRequest.getCustomerId().equals(order.getCustomerId())) {
                order.setCustomerName(null);
                order.setCustomerPhone(null);
            }
            if (safeRequest.getCustomerId() != null) {
                order.setCustomerId(safeRequest.getCustomerId());
            }
            if (safeRequest.getCustomerName() != null && !safeRequest.getCustomerName().isBlank()) {
                order.setCustomerName(safeRequest.getCustomerName());
            }
            if (safeRequest.getCustomerPhone() != null && !safeRequest.getCustomerPhone().isBlank()) {
                order.setCustomerPhone(safeRequest.getCustomerPhone());
            }
            prepareCustomerFields(order);
            Order savedForCustomer = orderRepository.saveAndFlush(order);
            linkCustomersToSavedOrder(savedForCustomer);
            // Re-read to get linked customers hydrated
            order.setCustomerId(savedForCustomer.getCustomerId());
            order.setCustomerName(savedForCustomer.getCustomerName());
            order.setCustomerPhone(savedForCustomer.getCustomerPhone());
            order.setCustomers(savedForCustomer.getCustomers());
            log.info("Attached customer during settlement | orderId={} | customerId={} | customerName={}",
                    order.getId(), order.getCustomerId(), order.getCustomerName());
        }

        // Process loyalty redemption if points are specified in settlement
        if (safeRequest.getRedeemPoints() != null && safeRequest.getRedeemPoints() > 0) {
            UUID custId = order.getCustomerId();
            if (custId == null && order.getCustomers() != null && !order.getCustomers().isEmpty()) {
                custId = order.getCustomers().get(0).getId();
            }
            // Failure throws BusinessException: settlement rolls back and the POS shows the reason.
            applyLoyaltyRedemption(order, custId, safeRequest.getRedeemPoints(), order.getLoyaltyAmount(),
                    paymentMethod);
        } else if (isPositive(order.getLoyaltyAmount())
                && (order.getRedeemPoints() == null || order.getRedeemPoints() <= 0)) {
            throw new BusinessException("A loyalty discount was applied without redeeming any points.");
        }

        order.setReference(paymentMethod);
        order.setOrderStatus("COMPLETED");
        order.setPaymentStatus("PAID");

        String settlementDescription = buildSettlementDescription(safeRequest, paymentMethod);
        if (!settlementDescription.isBlank()) {
            order.setDescription(appendDescription(order.getDescription(), settlementDescription));
        }

        Order saved = orderRepository.save(order);

        // Fix: update existing invoice if discount/roundoff changed the total
        Invoice linkedInvoice = null;
        List<Invoice> existingInvoices = invoiceRepository.findByOrderId(saved.getId());
        for (Invoice existingInv : existingInvoices) {
            if (!"VOID".equalsIgnoreCase(existingInv.getStatus())) {
                existingInv.setTotalAmount(preRoundOffTotal(saved));
                existingInv.setAmountDue(saved.getGrandTotal());
                existingInv.setRoundOffAmount(saved.getRoundOffAmount());
                existingInv.setGrossAmount(saved.getGrossAmount());
                existingInv.setTotalTaxAmount(saved.getTotalTaxAmount());
                existingInv.setTotalDiscountAmount(saved.getTotalDiscountAmount());
                existingInv.setTaxableAmount(computeTaxableSum(saved.getLines()));
                invoiceRepository.save(existingInv);
                accountingPostingService.replaceInvoiceJournal(saved, existingInv,
                        "Invoice amount corrected after discount/roundoff");
                linkedInvoice = existingInv;
            }
        }

        Invoice generatedInv = generateInvoice(saved);
        if (linkedInvoice == null) {
            linkedInvoice = generatedInv;
        }

        BigDecimal payable = saved.getGrandTotal();
        BigDecimal amountPaid = safeRequest.getAmountPaid() != null
                ? moneyValue(safeRequest.getAmountPaid())
                : payable;
        BigDecimal settleRoundOff = saved.getRoundOffAmount() != null ? saved.getRoundOffAmount() : BigDecimal.ZERO;
        if (safeRequest.getAmountPaid() != null && settleRoundOff.compareTo(BigDecimal.ZERO) != 0) {
            BigDecimal preRoundOff = payable.subtract(settleRoundOff);
            if (amountPaid.compareTo(preRoundOff) == 0) {
                amountPaid = payable;
            }
        }

        // Validate payment invariant: amount_paid = invoice_total + round_off_amount.
        // The invoice total is the pre-round-off amount, so it is used as-is.
        BigDecimal invoiceTotal = linkedInvoice != null
                ? moneyValue(linkedInvoice.getTotalAmount())
                : preRoundOffTotal(saved);
        validatePaymentInvariant(invoiceTotal, settleRoundOff, amountPaid);

        generatePayment(saved, paymentMethod, null, amountPaid, settlementDescription,
                safeRequest.getCashAmount(), safeRequest.getOnlineAmount(), safeRequest.getPaymentSplits(),
                settleRoundOff);
        accountingPostingService.postSaleCogs(saved);

        handleTableStatus(saved);

        if (saved.getOrderType() == OrderType.PURCHASE && "COMPLETED".equalsIgnoreCase(saved.getOrderStatus())) {
            processInventoryForOrder(saved);
        } else if (isSaleOrder(saved)
                && !"CANCELLED".equalsIgnoreCase(saved.getOrderStatus())) {
            if (!Boolean.TRUE.equals(saved.getIsStockDeducted())) {
                validateNonStockSalesPolicy(saved);
            }
            deductStockForSale(saved);
        }

        Order hydrated = hydrateOrder(saved);
        hydrated.setWarnings(saved.getWarnings());
        hydrated.setSkipAutoPrintKinds(safeRequest.getSkipAutoPrintKinds());
        hydrated.setInvoicePdfBase64(safeRequest.getPdfBase64());
        enqueueCloudPrintJobs(hydrated);

        try {
            if (hydrated.getOrderType() == OrderType.SALE) {
                pushNotificationService.sendOrderSettledPush(hydrated);
            }
        } catch (Exception ex) {
            log.error("Failed to send push notification for settled order {}", hydrated.getId(), ex);
        }

        try {
            boolean deferWhatsApp = Boolean.TRUE.equals(safeRequest.getDeferWhatsAppDispatch());
            if (whatsAppService != null && deferWhatsApp) {
                whatsAppService.reserveForClientDispatch(hydrated.getId());
            } else if (whatsAppService != null) {
                whatsAppService.sendOrderSettledBillAsync(hydrated);
            }
        } catch (Exception ex) {
            log.warn("Failed to dispatch WhatsApp bill for settled order {}", hydrated.getId(), ex);
        }

        publishLoyaltyEventIfApplicable(hydrated);

        publishOrderStatusUpdate(saved);
        return hydrated;
    }

    @Transactional
    public Order completeCreditOrder(UUID id, OrderCreditCompletionRequest request) {
        Order order = getOrder(id);
        ensureOrderCanChange(order, "settle");
        if ("PAID".equalsIgnoreCase(order.getPaymentStatus())) {
            throw new BusinessException("Paid orders cannot be converted to credit");
        }

        OrderCreditCompletionRequest safeRequest = request == null ? new OrderCreditCompletionRequest() : request;
        if (safeRequest.getConfirmStockWarning() != null) {
            order.setConfirmStockWarning(safeRequest.getConfirmStockWarning());
        }
        order.setCreditCustomerId(safeRequest.getCreditCustomerId() != null ? safeRequest.getCreditCustomerId()
                : order.getCreditCustomerId());
        prepareCreditCustomer(order, true);
        prepareCustomerFields(order);

        if (safeRequest.getDiscountAmount() != null) {
            order.setOrderDiscountValue(BigDecimal.ZERO);
            recalculateOrderTotals(order);
            BigDecimal lineDiscountSum = order.getTotalDiscountAmount() != null ? order.getTotalDiscountAmount()
                    : BigDecimal.ZERO;

            BigDecimal requestedTotalDiscount = moneyValue(safeRequest.getDiscountAmount());
            BigDecimal orderDiscountValue = requestedTotalDiscount.subtract(lineDiscountSum).max(BigDecimal.ZERO);

            order.setOrderDiscountType("AMOUNT");
            order.setOrderDiscountValue(orderDiscountValue);
            order.setDiscountSource(com.restaurant.pos.order.domain.DiscountSource.MANUAL);
        }

        // Credit orders must never have round-off applied
        order.setRoundOffAmount(BigDecimal.ZERO);
        order.setRoundOffMode("DISABLED");

        recalculateOrderTotals(order);

        order.setReference("CREDIT");
        order.setOrderStatus("COMPLETED");
        order.setPaymentStatus("PENDING");
        order.setIsCredit(true);
        if (safeRequest.getDescription() != null && !safeRequest.getDescription().isBlank()) {
            order.setDescription(appendDescription(order.getDescription(), safeRequest.getDescription().trim()));
        }

        Order saved = orderRepository.save(order);
        linkCustomersToSavedOrder(saved);
        List<Invoice> invoices = invoiceRepository.findByOrderId(saved.getId());
        if (invoices.isEmpty()) {
            generateInvoice(saved);
        } else {
            for (Invoice invoice : invoices) {
                if (isVoidStatus(invoice.getStatus()) || isVoidStatus(invoice.getDocStatus())) {
                    continue;
                }
                invoice.setCustomerId(saved.getCustomerId());
                invoice.setCreditCustomerId(saved.getCreditCustomerId());
                invoice.setIsCredit(true);
                invoice.setTotalAmount(preRoundOffTotal(saved));
                invoice.setAmountDue(saved.getGrandTotal());
                invoice.setRoundOffAmount(saved.getRoundOffAmount());
                invoice.setGrossAmount(saved.getGrossAmount());
                invoice.setTotalTaxAmount(saved.getTotalTaxAmount());
                invoice.setTotalDiscountAmount(saved.getTotalDiscountAmount());
                invoice.setTaxableAmount(computeTaxableSum(saved.getLines()));
                invoice.setStatus("UNPAID");
                invoice.setIsPaid(false);
                Invoice updatedInvoice = invoiceRepository.save(invoice);
                accountingPostingService.replaceInvoiceJournal(saved, updatedInvoice, "Credit customer attached");
            }
        }
        accountingPostingService.postSaleCogs(saved);

        // Deduct stock on credit completion (idempotency guard prevents duplicates)
        if (isSaleOrder(saved)
                && !"CANCELLED".equalsIgnoreCase(saved.getOrderStatus())) {
            if (!Boolean.TRUE.equals(saved.getIsStockDeducted())) {
                validateNonStockSalesPolicy(saved);
            }
            deductStockForSale(saved);
        }

        handleTableStatus(saved);
        Order hydrated = hydrateOrder(saved);
        hydrated.setWarnings(saved.getWarnings());
        hydrated.setSkipAutoPrintKinds(safeRequest.getSkipAutoPrintKinds());
        hydrated.setInvoicePdfBase64(safeRequest.getPdfBase64());
        enqueueCloudPrintJobs(hydrated);

        try {
            boolean deferWhatsApp = Boolean.TRUE.equals(safeRequest.getDeferWhatsAppDispatch());
            if (whatsAppService != null && deferWhatsApp) {
                whatsAppService.reserveForClientDispatch(hydrated.getId());
            } else if (whatsAppService != null) {
                whatsAppService.sendOrderSettledBillAsync(hydrated);
            }
        } catch (Exception ex) {
            log.warn("Failed to dispatch WhatsApp bill for credit completed order {}", hydrated.getId(), ex);
        }

        return hydrated;
    }

    /** Joins another table to an open order; the table is occupied until the order closes or it is removed. */
    @Transactional
    public Order addTable(UUID id, OrderAddTableRequest request) {
        if (request == null || request.getTableId() == null) {
            throw new IllegalArgumentException("Table is required");
        }

        Order order = getOrder(id);
        ensureOrderCanChange(order, "add a table to");
        if (order.getTableId() == null) {
            throw new BusinessException("This order has no table to join another table to.");
        }
        UUID tableId = request.getTableId();
        if (tableId.equals(order.getTableId()) || orderTableService.linkedTableIds(order.getId()).contains(tableId)) {
            throw new BusinessException("This table is already on the order.");
        }

        orderTableService.linkTable(order, tableId);
        handleTableStatus(order);
        publishOrderStatusUpdate(order);
        return hydrateOrder(order);
    }

    /** Releases a joined table from an open order. The primary table can only be changed by moving the order. */
    @Transactional
    public Order removeTable(UUID id, UUID tableId) {
        if (tableId == null) {
            throw new IllegalArgumentException("Table is required");
        }

        Order order = getOrder(id);
        ensureOrderCanChange(order, "remove a table from");
        if (tableId.equals(order.getTableId())) {
            throw new BusinessException("The primary table cannot be removed; move the order to another table instead.");
        }

        orderTableService.unlinkTable(order, tableId);
        publishOrderStatusUpdate(order);
        return hydrateOrder(order);
    }

    @Transactional
    public Order moveTable(UUID id, OrderMoveTableRequest request) {
        if (request == null || request.getTableId() == null) {
            throw new IllegalArgumentException("Target table is required");
        }

        Order order = getOrder(id);
        ensureOrderCanChange(order, "move");

        UUID oldTableId = order.getTableId();
        RestaurantTable targetTable = getTenantTable(request.getTableId());
        if (oldTableId == null || !oldTableId.equals(targetTable.getId())) {
            TableStatusRules.ensureTableAvailableForOrder(targetTable);
        }

        order.setTableId(targetTable.getId());
        order.setTableNumber(targetTable.getTableNumber());
        order.setFulfillmentType("DINE_IN");

        Order saved = orderRepository.save(order);
        if (oldTableId != null && !oldTableId.equals(targetTable.getId())) {
            setTableStatus(oldTableId, "AVAILABLE", saved.getOrgId());
        }
        findTenantTableForOrder(targetTable.getId(), saved.getOrgId())
                .ifPresent(table -> orderTableService.replacePrimary(saved, table));
        handleTableStatus(saved);
        publishOrderStatusUpdate(saved);
        return hydrateOrder(saved);
    }

    @Transactional
    public Order cancelOrder(UUID id, OrderCancelRequest request) {
        Order order = getOrder(id);
        ensureOrderCanChange(order, "cancel");

        boolean wasStockDeducted = isSaleOrder(order) && (
                Boolean.TRUE.equals(order.getIsStockDeducted())
                || hasStockDeductionLedger(order.getId())
        );
        boolean wasCompletedPurchase = order.getOrderType() == OrderType.PURCHASE
                && "COMPLETED".equalsIgnoreCase(order.getOrderStatus());

        String reason = request != null ? request.getReason() : null;
        order.setOrderStatus("CANCELLED");
        if (isSaleOrder(order)) {
            order.setPaymentStatus("VOID");
        }
        if (reason != null && !reason.isBlank()) {
            String cancelNote = "Cancel reason: " + reason.trim();
            order.setDescription(appendDescription(order.getDescription(), cancelNote));
            order.setRemarks(appendDescription(order.getRemarks(), cancelNote));
        }

        Order saved = orderRepository.save(order);
        if (isSaleOrder(saved)) {
            voidLinkedInvoices(saved, "Order cancelled");
            voidLinkedPayments(saved, "Order cancelled");
            accountingPostingService.reverseSaleCogs(saved, "Order cancelled");
            if (wasStockDeducted) {
                restoreStockForSale(saved);
                saved.setIsStockDeducted(false);
                orderRepository.save(saved);
            }
            // ── Publish loyalty reversal event ───
            // Always publish when cancelling a sale order: the listener/command service
            // checks whether actual transactions exist for this order and reverses them.
            eventPublisher.publishEvent(new LoyaltyOrderCancelledEvent(this, saved));
        } else {
            voidUnpaidLinkedInvoices(saved, "Order cancelled");
            if (wasCompletedPurchase) {
                reverseStockIntakeForPurchase(saved);
            }
        }

        handleTableStatus(saved);
        publishOrderStatusUpdate(saved);
        return hydrateOrder(saved);
    }

    @Transactional
    public Invoice generateInvoice(Order order) {
        return generateInvoice(order, null, null);
    }

    @Transactional
    public Invoice generateInvoice(Order order, UUID originalInvoiceId) {
        return generateInvoice(order, originalInvoiceId, null);
    }

    @Transactional
    public Invoice generateInvoice(Order order, UUID originalInvoiceId, String requestedInvoiceNo) {
        return generateInvoice(order, originalInvoiceId, requestedInvoiceNo, null);
    }

    @Transactional
    public Invoice generateInvoice(Order order, UUID originalInvoiceId, String requestedInvoiceNo, Integer requestedDailyBillNo) {
        if (!invoiceRepository.findByOrderId(order.getId()).isEmpty())
            return null;

        UUID clientId = order.getClientId();
        UUID orgId = order.getOrgId();

        // Determine invoice document type from order type
        OrderType orderType = order.getOrderType() == null ? OrderType.SALE : order.getOrderType();
        DocumentType invoiceDocType = switch (orderType) {
            case PURCHASE -> DocumentType.VENDOR_BILL;
            case EXPENSE -> DocumentType.EXPENSE_RECEIPT;
            default -> DocumentType.CUSTOMER_INVOICE;
        };

        String invNo = resolveDocumentNumber(order, invoiceDocType, requestedInvoiceNo);

        // Map to entity InvoiceType
        InvoiceType invoiceType = switch (invoiceDocType) {
            case VENDOR_BILL -> InvoiceType.VENDOR_BILL;
            case EXPENSE_RECEIPT -> InvoiceType.EXPENSE_RECEIPT;
            default -> InvoiceType.CUSTOMER_INVOICE;
        };

        Integer dailyBillNo = (requestedDailyBillNo != null && requestedDailyBillNo > 0)
                ? requestedDailyBillNo
                : null;

        if (dailyBillNo == null && originalInvoiceId != null) {
            dailyBillNo = invoiceRepository.findById(originalInvoiceId)
                    .map(Invoice::getDailyBillNo)
                    .filter(n -> n != null && n > 0)
                    .orElse(null);
        }

        if (dailyBillNo == null && order.getDailyBillNo() != null && order.getDailyBillNo() > 0) {
            dailyBillNo = order.getDailyBillNo();
        }

        if (dailyBillNo == null && order.getOriginalOrderId() != null) {
            List<Invoice> prevInvoices = invoiceRepository.findByOrderId(order.getOriginalOrderId());
            for (Invoice prevInv : prevInvoices) {
                if (prevInv.getDailyBillNo() != null && prevInv.getDailyBillNo() > 0) {
                    dailyBillNo = prevInv.getDailyBillNo();
                    break;
                }
            }
        }

        LocalDateTime invoiceDate = sourceBusinessDateTime(order);
        if (dailyBillNo == null && invoiceType == InvoiceType.CUSTOMER_INVOICE) {
            LocalDateTime start = invoiceDate.toLocalDate().atStartOfDay();
            LocalDateTime end = invoiceDate.toLocalDate().atTime(23, 59, 59, 999999999);
            int maxNo = invoiceRepository.findMaxDailyBillNo(clientId, orgId, start, end);
            dailyBillNo = maxNo + 1;
        }

        Invoice invoice = Invoice.builder()
                .invoiceType(invoiceType)
                .terminalId(order.getTerminalId())
                .sourceDeviceId(order.getSourceDeviceId())
                .sourceTerminalId(order.getSourceTerminalId())
                .sourceOperationId(order.getSourceOperationId())
                .sourceOfflineId(order.getSourceOfflineId())
                .sourceLocalRef(order.getSourceLocalRef())
                .offlineCreatedAt(order.getOfflineCreatedAt())
                .syncOrigin(order.getSyncOrigin())
                .orderId(order.getId())
                .customerId(order.getCustomerId())
                .creditCustomerId(Boolean.TRUE.equals(order.getIsCredit()) ? order.getCreditCustomerId() : null)
                .vendorId(order.getVendorId())
                .invoiceNo(invNo)
                .invoiceDate(sourceUtcDateTime(order))
                .dailyBillNo(dailyBillNo)
                .totalAmount(preRoundOffTotal(order))
                .amountDue(order.getGrandTotal())
                .roundOffAmount(order.getRoundOffAmount())
                .redeemPoints(order.getRedeemPoints())
                .loyaltyAmount(order.getLoyaltyAmount())
                .status("UNPAID")
                .isPaid(false)
                .isCredit(Boolean.TRUE.equals(order.getIsCredit()))
                .originalInvoiceId(originalInvoiceId)
                // GST Discount Engine fields (V1_110)
                .grossAmount(order.getGrossAmount())
                .totalTaxAmount(order.getTotalTaxAmount())
                .totalDiscountAmount(order.getTotalDiscountAmount())
                .taxableAmount(computeTaxableSum(order.getLines()))
                .discountSource(order.getDiscountSource())
                .discountCalculationVersion(DiscountEngineVersion.CURRENT)
                .build();

        invoice.setClientId(clientId);
        invoice.setOrgId(orgId);

        if (order.getLines() != null) {
            for (OrderLine ol : order.getLines()) {
                // Skip soft-deleted / inactive lines — they must not appear on the invoice
                if (!"Y".equalsIgnoreCase(ol.getIsactive()))
                    continue;
                invoice.addLine(toInvoiceLine(ol));
            }
        }

        Invoice savedInvoice = invoiceRepository.save(invoice);

        // Update transient fields on the order so downstream print jobs have them
        order.setInvoiceNo(savedInvoice.getInvoiceNo());
        order.setDailyBillNo(savedInvoice.getDailyBillNo());

        accountingPostingService.postInvoice(order, savedInvoice);
        return savedInvoice;
    }

    /** Invoice line snapshot of an order line (the fields generateInvoice has always copied). */
    private InvoiceLine toInvoiceLine(OrderLine ol) {
        return InvoiceLine.builder()
                        .orderLineId(ol.getId())
                        .productId(ol.getProductId())
                        .variantId(ol.getVariantId())
                        .productName(ol.getProductName())
                        .categoryName(ol.getCategoryName())
                        .isPackagedGood(ol.getIsPackagedGood())
                        .quantity(ol.getQuantity())
                        .unitOfMeasure(ol.getUnitOfMeasure())
                        .unitPrice(ol.getUnitPrice())
                        .taxRate(ol.getTaxRate())
                        .taxAmount(ol.getTaxAmount())
                        .discountAmount(ol.getDiscountAmount())
                        .lineTotal(ol.getLineTotal())
                        .isactive(ol.getIsactive())
                        .createdBy(ol.getCreatedBy() != null ? ol.getCreatedBy().toString() : null)
                        .updatedBy(ol.getUpdatedBy() != null ? ol.getUpdatedBy().toString() : null)
                        // GST Enrichment snapshot (V1_110) — immutable; reuse for credit notes
                        .grossLineAmount(ol.getGrossLineAmount())
                        .unitPriceExTax(ol.getUnitPriceExTax())
                        .taxableAmount(ol.getTaxableAmount())
                        .taxType(ol.getTaxType())
                        .taxSnapshotRate(ol.getTaxSnapshotRate())
                        .taxCode(ol.getTaxCode())
                        .taxName(ol.getTaxName())
                        .manualDiscountAmount(ol.getManualDiscountAmount())
                        .manualDiscountPercent(ol.getManualDiscountPercent())
                        .allocatedOrderDiscount(ol.getAllocatedOrderDiscount())
                        .uomPrecision(ol.getUomPrecision())
                        .build();
    }

    private void applyOrderTotalsToInvoice(Invoice invoice, Order order) {
        invoice.setTotalAmount(preRoundOffTotal(order));
        invoice.setAmountDue(order.getGrandTotal());
        invoice.setRoundOffAmount(order.getRoundOffAmount());
        invoice.setTotalDiscountAmount(order.getTotalDiscountAmount());
        invoice.setTotalTaxAmount(order.getTotalTaxAmount());
        invoice.setGrossAmount(order.getGrossAmount());
        invoice.setTaxableAmount(computeTaxableSum(order.getLines()));
    }

    private static void copyLineAmounts(OrderLine ol, InvoiceLine invLine) {
        invLine.setDiscountAmount(ol.getDiscountAmount());
        invLine.setManualDiscountAmount(ol.getManualDiscountAmount());
        invLine.setManualDiscountPercent(ol.getManualDiscountPercent());
        invLine.setAllocatedOrderDiscount(ol.getAllocatedOrderDiscount());
        invLine.setTaxAmount(ol.getTaxAmount());
        invLine.setLineTotal(ol.getLineTotal());
        invLine.setGrossLineAmount(ol.getGrossLineAmount());
        invLine.setUnitPriceExTax(ol.getUnitPriceExTax());
        invLine.setTaxableAmount(ol.getTaxableAmount());
    }

    @Transactional
    public void generatePayment(Order order) {
        generatePayment(order, "CASH");
    }

    @Transactional
    public void generatePayment(Order order, String paymentMethod) {
        generatePayment(order, paymentMethod, null);
    }

    @Transactional
    public void generatePayment(Order order, String paymentMethod, String requestedPaymentNo) {
        generatePayment(order, paymentMethod, requestedPaymentNo, order.getGrandTotal(), null);
    }

    @Transactional
    public void generatePayment(Order order, String paymentMethod, String requestedPaymentNo, BigDecimal amountPaid,
            String description) {
        generatePayment(order, paymentMethod, requestedPaymentNo, amountPaid, description, null, null);
    }

    @Transactional
    public void generatePayment(Order order, String paymentMethod, String requestedPaymentNo, BigDecimal amountPaid,
            String description,
            BigDecimal cashAmount, BigDecimal onlineAmount) {
        generatePayment(order, paymentMethod, requestedPaymentNo, amountPaid, description, cashAmount, onlineAmount,
                null);
    }

    /**
     * Overload that also records the round-off amount on the payment (cash
     * settlement use-case).
     */
    @Transactional
    public void generatePayment(Order order, String paymentMethod, String requestedPaymentNo, BigDecimal amountPaid,
            String description,
            BigDecimal cashAmount, BigDecimal onlineAmount,
            List<OrderSettleRequest.PaymentSplitRequest> paymentSplits,
            BigDecimal roundOffAmount) {
        generatePaymentInternal(order, paymentMethod, requestedPaymentNo, amountPaid, description, cashAmount,
                onlineAmount, paymentSplits, roundOffAmount);
    }

    @Transactional
    public void generatePayment(Order order, String paymentMethod, String requestedPaymentNo, BigDecimal amountPaid,
            String description,
            BigDecimal cashAmount, BigDecimal onlineAmount,
            List<OrderSettleRequest.PaymentSplitRequest> paymentSplits) {
        generatePaymentInternal(order, paymentMethod, requestedPaymentNo, amountPaid, description, cashAmount,
                onlineAmount, paymentSplits, null);
    }

    @Transactional
    private void generatePaymentInternal(Order order, String paymentMethod, String requestedPaymentNo,
            BigDecimal amountPaid, String description,
            BigDecimal cashAmount, BigDecimal onlineAmount,
            List<OrderSettleRequest.PaymentSplitRequest> paymentSplits,
            BigDecimal roundOffAmount) {
        if (order.getPaymentNo() != null && !order.getPaymentNo().isEmpty())
            return;
        if (!paymentRepository.findByOrderId(order.getId()).isEmpty())
            return;

        // Try to find the invoice
        List<Invoice> invoices = invoiceRepository.findByOrderId(order.getId());
        if (invoices.isEmpty()) {
            throw new BusinessException("Cannot generate payment: no active invoice found for order " + order.getId());
        }
        Invoice invoice = invoices.get(0);
        if (invoice != null) {
            accountingPostingService.postInvoice(order, invoice);
        }

        // INBOUND = money received (Sales), OUTBOUND = money paid (Purchase/Expense)
        DocumentType paymentDocType = (order.getOrderType() == null || order.getOrderType() == OrderType.SALE)
                ? DocumentType.INBOUND_PAYMENT
                : DocumentType.OUTBOUND_PAYMENT;

        PaymentType paymentType = (paymentDocType == DocumentType.INBOUND_PAYMENT)
                ? PaymentType.INBOUND
                : PaymentType.OUTBOUND;

        List<Payment> savedPayments = new ArrayList<>();

        if (paymentSplits != null && !paymentSplits.isEmpty()) {
            BigDecimal totalSplit = BigDecimal.ZERO;
            for (OrderSettleRequest.PaymentSplitRequest split : paymentSplits) {
                BigDecimal splitAmount = moneyValue(split.getAmount());
                totalSplit = totalSplit.add(splitAmount);
                savedPayments.add(createSinglePayment(order, invoice, split.getPaymentMethod(), requestedPaymentNo,
                        splitAmount, description, split.getReferenceNo(), roundOffAmount, paymentType));
            }
            if (moneyValue(totalSplit).compareTo(moneyValue(amountPaid)) != 0) {
                throw new BusinessException("Payment split total must equal amount paid");
            }
        } else {
            String method = (cashAmount != null && cashAmount.compareTo(BigDecimal.ZERO) > 0) ? "CASH"
                    : ((onlineAmount != null && onlineAmount.compareTo(BigDecimal.ZERO) > 0) ? "ONLINE"
                            : normalizePaymentMethod(paymentMethod));
            savedPayments.add(createSinglePayment(order, invoice, method, requestedPaymentNo, amountPaid, description,
                    null, roundOffAmount, paymentType));
        }

        // Update Invoice status if it exists.
        // invoice.totalAmount is pre-round-off, while amountPaid is the rounded grand total.
        // Add the round-off back before comparing, otherwise a fully paid bill shows PARTIAL with a wrong due.
        if (invoice != null) {
            BigDecimal effectiveRoundOff = roundOffAmount != null ? roundOffAmount
                    : (order.getRoundOffAmount() != null ? order.getRoundOffAmount() : BigDecimal.ZERO);
            BigDecimal payableTotal = moneyValue(invoice.getTotalAmount()).add(moneyValue(effectiveRoundOff));
            BigDecimal due = payableTotal.subtract(moneyValue(amountPaid));
            if (due.compareTo(BigDecimal.ZERO) <= 0) {
                invoice.setStatus("PAID");
                invoice.setIsPaid(true);
                invoice.setAmountDue(BigDecimal.ZERO);
            } else {
                invoice.setStatus("PARTIAL");
                invoice.setIsPaid(false);
                invoice.setAmountDue(due);
            }
            invoiceRepository.save(invoice);
        }
        for (Payment p : savedPayments) {
            accountingPostingService.postPayment(order, p);
        }
    }

    private Payment createSinglePayment(Order order, Invoice invoice, String method, String reqNo, BigDecimal amount,
            String desc, String refNo, BigDecimal roundOff, PaymentType type) {
        String payNo = (refNo != null && !refNo.isBlank()) ? refNo
                : resolveDocumentNumber(order,
                        (type == PaymentType.INBOUND ? DocumentType.INBOUND_PAYMENT : DocumentType.OUTBOUND_PAYMENT),
                        reqNo);

        Payment payment = Payment.builder()
                .paymentType(type)
                .terminalId(order.getTerminalId())
                .sourceDeviceId(order.getSourceDeviceId())
                .sourceTerminalId(order.getSourceTerminalId())
                .sourceOperationId(order.getSourceOperationId())
                .sourceOfflineId(order.getSourceOfflineId())
                .sourceLocalRef(order.getSourceLocalRef())
                .offlineCreatedAt(order.getOfflineCreatedAt())
                .syncOrigin(order.getSyncOrigin())
                .orderId(order.getId())
                .invoiceId(invoice != null ? invoice.getId() : null)
                .customerId(order.getCustomerId())
                .creditCustomerId(Boolean.TRUE.equals(order.getIsCredit()) ? order.getCreditCustomerId() : null)
                .paymentMethod(normalizePaymentMethod(method))
                .paymentDate(sourceUtcDateTime(order))
                .amountPaid(moneyValue(amount))
                .referenceNo(payNo)
                .description(desc)
                .invoiceTotal(
                        invoice != null ? moneyValue(invoice.getTotalAmount()) : moneyValue(order.getGrandTotal()))
                .roundOffAmount(roundOff != null ? roundOff.setScale(moneyScale(order), RoundingMode.HALF_UP)
                        : (order.getRoundOffAmount() != null
                                ? order.getRoundOffAmount().setScale(moneyScale(order), RoundingMode.HALF_UP)
                                : BigDecimal.ZERO))
                .build();

        payment.setClientId(order.getClientId());
        payment.setOrgId(order.getOrgId());
        Payment saved = paymentRepository.save(payment);

        if (invoice != null) {
            PaymentAllocation allocation = PaymentAllocation.builder()
                    .paymentId(saved.getId())
                    .invoiceId(invoice.getId())
                    .orderId(order.getId())
                    .creditCustomerId(order.getCreditCustomerId())
                    .allocatedAmount(moneyValue(amount))
                    .allocationDate(saved.getPaymentDate())
                    .status("POSTED")
                    .notes("Checkout payment allocation")
                    .build();
            allocation.setClientId(saved.getClientId());
            allocation.setOrgId(saved.getOrgId());
            paymentAllocationRepository.save(allocation);
        }
        return saved;
    }

    /** Rejects duplicate ids and the primary table before anything is linked; returns the ids to join. */
    private List<UUID> validateAdditionalTableIds(Order order) {
        List<UUID> requested = order.getAdditionalTableIds();
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        if (order.getTableId() == null) {
            throw new BusinessException("Select a primary table before joining additional tables.");
        }
        Set<UUID> seen = new java.util.HashSet<>();
        for (UUID tableId : requested) {
            if (tableId == null) {
                throw new BusinessException("Additional table id must not be null.");
            }
            if (tableId.equals(order.getTableId())) {
                throw new BusinessException("The primary table cannot also be joined as an additional table.");
            }
            if (!seen.add(tableId)) {
                throw new BusinessException("The same table cannot be joined to an order twice.");
            }
        }
        return List.copyOf(requested);
    }

    /** True when the order is settled or cancelled, i.e. its tables are released rather than occupied. */
    private boolean closesTables(Order order) {
        return "COMPLETED".equalsIgnoreCase(order.getOrderStatus()) ||
                "CANCELLED".equalsIgnoreCase(order.getOrderStatus()) ||
                "PAID".equalsIgnoreCase(order.getPaymentStatus());
    }

    private void handleTableStatus(Order order) {
        if (order.getTableId() == null)
            return;

        boolean shouldRelease = closesTables(order);

        String nextStatus = shouldRelease
                ? "AVAILABLE"
                : "BILLED".equalsIgnoreCase(order.getOrderStatus()) ? "BILLED" : "OCCUPIED";

        // Every linked (merged) table follows the order; the single-table update below is the
        // fallback for orders created before order_tables existed (no rows to release/occupy).
        if (shouldRelease) {
            orderTableService.releaseAll(order);
        } else {
            orderTableService.occupyAll(order);
        }

        findTenantTableForOrder(order.getTableId(), order.getOrgId()).ifPresent(table -> {
            if (!nextStatus.equalsIgnoreCase(String.valueOf(table.getStatus()))) {
                table.setStatus(nextStatus);
                tableRepository.saveAndFlush(table);
            }
        });
    }

    private RestaurantTable getTenantTable(UUID tableId) {
        UUID tenantId = TenantContext.getCurrentTenant();
        UUID orgId = branchContext.getReadOrgId(null);
        if (orgId == null) {
            return tableRepository.findByIdAndClientId(tableId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Target table not found"));
        }
        return tableRepository.findByIdAndClientIdAndOrgId(tableId, tenantId, orgId)
                .orElseThrow(() -> new ResourceNotFoundException("Target table not found"));
    }

    private Optional<RestaurantTable> findTenantTableForOrder(UUID tableId, UUID orgId) {
        UUID tenantId = TenantContext.getCurrentTenant();
        if (orgId == null) {
            return tableRepository.findByIdAndClientId(tableId, tenantId);
        }
        return tableRepository.findByIdAndClientIdAndOrgId(tableId, tenantId, orgId);
    }

    private void setTableStatus(UUID tableId, String status, UUID orgId) {
        findTenantTableForOrder(tableId, orgId).ifPresent(table -> {
            table.setStatus(status);
            tableRepository.save(table);
        });
    }

    /**
     * A MERGED order's items now live on the order it was merged into; changing, billing or
     * settling it would charge those items twice. Edits (updateOrder) and status patches do not go
     * through ensureOrderCanChange, so they call this directly.
     */
    private static void rejectMergedOrder(Order order, String action) {
        if (order != null && "MERGED".equalsIgnoreCase(order.getOrderStatus())) {
            throw new IllegalStateException("Cannot " + action + " a merged order");
        }
    }

    void ensureOrderCanChange(Order order, String action) {
        if (order == null) {
            throw new ResourceNotFoundException("Order not found");
        }
        String status = String.valueOf(order.getOrderStatus());
        if ("CANCELLED".equalsIgnoreCase(status) || "VOID".equalsIgnoreCase(status)) {
            throw new IllegalStateException("Cannot " + action + " a " + status.toLowerCase() + " order");
        }
        rejectMergedOrder(order, action);
        if (!"settle".equalsIgnoreCase(action)
                && !"cancel".equalsIgnoreCase(action)
                && order.getOrderType() != OrderType.PURCHASE
                && ("COMPLETED".equalsIgnoreCase(status) || "PAID".equalsIgnoreCase(order.getPaymentStatus()))) {
            throw new IllegalStateException("Cannot " + action + " a completed order");
        }
    }

    private void voidLinkedInvoices(Order order, String reason) {
        invoiceRepository.findByOrderId(order.getId()).forEach(invoice -> {
            if (!isVoidStatus(invoice.getStatus()) && !isVoidStatus(invoice.getDocStatus())) {
                accountingPostingService.reverseInvoice(invoice, reason);
            }
            invoice.setStatus("VOID");
            invoice.setDocStatus("VOIDED");
            invoice.setIsPaid(false);
            invoice.setAmountDue(BigDecimal.ZERO);
            invoiceRepository.save(invoice);
        });
    }

    /**
     * Brings the order's open (non-void) invoices in line with the order after lines were added from
     * another order (merge): header totals set as the discount-edit path sets them, existing invoice
     * lines re-copied from their order line, a new invoice line for each active order line not on the
     * invoice yet (built as generateInvoice builds it), then the journal is replaced. Callers make
     * sure no invoice is paid or part-paid.
     */
    void resyncOpenInvoices(Order order, String reason) {
        for (Invoice invoice : invoiceRepository.findByOrderId(order.getId())) {
            if (isVoidStatus(invoice.getStatus()) || isVoidStatus(invoice.getDocStatus())) {
                continue;
            }
            applyOrderTotalsToInvoice(invoice, order);
            java.util.Map<UUID, InvoiceLine> byOrderLine = new java.util.HashMap<>();
            for (InvoiceLine invLine : invoice.getLines()) {
                if (invLine.getOrderLineId() != null) {
                    byOrderLine.put(invLine.getOrderLineId(), invLine);
                }
            }
            for (OrderLine ol : order.getLines()) {
                if (!"Y".equalsIgnoreCase(ol.getIsactive())) {
                    continue;
                }
                InvoiceLine existing = byOrderLine.get(ol.getId());
                if (existing != null) {
                    copyLineAmounts(ol, existing);
                } else {
                    invoice.addLine(toInvoiceLine(ol));
                }
            }
            invoiceRepository.save(invoice);
            accountingPostingService.replaceInvoiceJournal(order, invoice, reason);
        }
    }

    void voidUnpaidLinkedInvoices(Order order, String reason) {
        invoiceRepository.findByOrderId(order.getId()).forEach(invoice -> {
            if (!Boolean.TRUE.equals(invoice.getIsPaid())) {
                if (!isVoidStatus(invoice.getStatus()) && !isVoidStatus(invoice.getDocStatus())) {
                    accountingPostingService.reverseInvoice(invoice, reason);
                }
                invoice.setStatus("VOID");
                invoice.setDocStatus("VOIDED");
                invoice.setIsPaid(false);
                invoice.setAmountDue(BigDecimal.ZERO);
                invoiceRepository.save(invoice);
            }
        });
    }

    private void voidLinkedPayments(Order order, String reason) {
        paymentRepository.findByOrderId(order.getId()).forEach(payment -> {
            if (isActivePayment(payment)) {
                accountingPostingService.reversePayment(payment, reason);
            }
            payment.setDocStatus("VOIDED");
            payment.setIsactive("N");
            paymentRepository.save(payment);
        });
    }

    private boolean isActivePayment(Payment payment) {
        return payment != null
                && !"N".equalsIgnoreCase(payment.getIsactive())
                && !isVoidStatus(payment.getDocStatus());
    }

    private boolean isSaleOrder(Order order) {
        return order != null && (order.getOrderType() == null || order.getOrderType() == OrderType.SALE);
    }

    private boolean isVoidStatus(String status) {
        return "VOID".equalsIgnoreCase(status) || "VOIDED".equalsIgnoreCase(status);
    }

    private String normalizePaymentMethod(String paymentMethod) {
        if (paymentMethod == null || paymentMethod.isBlank()) {
            return "CASH";
        }
        return paymentMethod.trim().toUpperCase();
    }

    @SuppressWarnings("unused")
    private String normalizePaymentSplitMethod(String paymentMethod) {
        if (paymentMethod == null || paymentMethod.isBlank()) {
            return "CASH";
        }
        return paymentMethod.trim().toUpperCase();
    }

    private boolean hasExplicitPaymentSplits(OrderSettleRequest request) {
        return request != null && request.getPaymentSplits() != null && !request.getPaymentSplits().isEmpty();
    }

    private boolean isCompletedCreditSale(Order order) {
        return isSaleOrder(order)
                && Boolean.TRUE.equals(order.getIsCredit())
                && "COMPLETED".equalsIgnoreCase(order.getOrderStatus())
                && !"PAID".equalsIgnoreCase(order.getPaymentStatus());
    }

    /**
     * Decimal places of the default currency (Currency Master) for the order's client and org,
     * falling back to the current tenant when the order carries no ids.
     */
    private int moneyScale(Order order) {
        UUID clientId = order != null && order.getClientId() != null ? order.getClientId() : TenantContext.getCurrentTenant();
        UUID orgId = order != null && order.getOrgId() != null ? order.getOrgId() : TenantContext.getCurrentOrg();
        return currencyScale.decimalPlaces(clientId, orgId);
    }

    private int moneyScale() {
        return moneyScale(null);
    }

    /** Invoice total is the pre-round-off amount; the round-off is carried separately on the invoice. */
    private BigDecimal preRoundOffTotal(Order order) {
        BigDecimal roundOff = order.getRoundOffAmount() != null ? order.getRoundOffAmount() : BigDecimal.ZERO;
        return moneyValue(order.getGrandTotal()).subtract(roundOff);
    }

    private BigDecimal moneyValue(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(moneyScale(), RoundingMode.HALF_UP);
    }

    /**
     * Sums the {@code taxableAmount} of all order lines.
     * Used to populate {@code invoices.taxable_amount} at invoice generation time.
     */
    private BigDecimal computeTaxableSum(List<OrderLine> lines) {
        if (lines == null)
            return BigDecimal.ZERO;
        return lines.stream()
                .filter(l -> l.getTaxableAmount() != null)
                .map(OrderLine::getTaxableAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(moneyScale(), RoundingMode.HALF_UP);
    }

    /**
     * Validates GST-related business rules before saving an order.
     * Throws {@link BusinessException} on violation.
     */
    private void validateGstFields(Order order) {
        if (order.getGrossAmount() != null && order.getGrossAmount().compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException("gross_amount must be >= 0");
        }
        BigDecimal totalDiscount = moneyValue(order.getTotalDiscountAmount());
        BigDecimal gross = moneyValue(order.getGrossAmount());
        if (gross.compareTo(BigDecimal.ZERO) > 0 && totalDiscount.compareTo(gross) > 0) {
            throw new BusinessException("total_discount_amount must not exceed gross_amount");
        }
        if (order.getLines() != null) {
            for (OrderLine line : order.getLines()) {
                BigDecimal lineGross = moneyValue(line.getGrossLineAmount());
                BigDecimal lineAlloc = moneyValue(line.getAllocatedOrderDiscount());
                if (lineAlloc.compareTo(BigDecimal.ZERO) < 0) {
                    throw new BusinessException(
                            "allocated_order_discount must be >= 0 on line: " + line.getProductName());
                }
                if (lineGross.compareTo(BigDecimal.ZERO) > 0 && lineAlloc.compareTo(lineGross) > 0) {
                    throw new BusinessException(
                            "allocated_order_discount exceeds gross_line_amount on line: " + line.getProductName());
                }
            }
        }
    }

    @SuppressWarnings("unused")
    private BigDecimal calculateUnroundedLinesTotal(Order order) {
        if (order.getLines() == null || order.getLines().isEmpty()) {
            return BigDecimal.ZERO;
        }
        return order.getLines().stream()
                .filter(OrderLine::isActive)
                .map(line -> line.getLineTotal() != null ? line.getLineTotal() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * Enforces the payment round-off invariant:
     * {@code amount_paid = invoice_total + round_off_amount}
     *
     * A tolerance of ±0.05 is allowed to accommodate floating-point edge cases
     * without being too strict. Throws {@link BusinessException} on violation.
     */
    private void validatePaymentInvariant(BigDecimal invoiceTotal, BigDecimal roundOff, BigDecimal amountPaid) {
        if (invoiceTotal == null || amountPaid == null)
            return;
        BigDecimal safeRoundOff = (roundOff == null ? BigDecimal.ZERO : roundOff);
        BigDecimal expected = invoiceTotal.add(safeRoundOff).setScale(moneyScale(), RoundingMode.HALF_UP);
        BigDecimal actual = amountPaid.setScale(moneyScale(), RoundingMode.HALF_UP);
        BigDecimal diff = expected.subtract(actual).abs();
        if (diff.compareTo(new BigDecimal("0.05")) > 0) {
            throw new BusinessException(String.format(
                    "Payment invariant violated: invoice_total(%s) + round_off(%s) = %s but amount_paid = %s",
                    invoiceTotal, safeRoundOff, expected, actual));
        }
    }

    private String buildSettlementDescription(OrderSettleRequest request, String paymentMethod) {
        if (request != null && request.getDescription() != null && !request.getDescription().isBlank()) {
            return request.getDescription().trim();
        }
        return "";
    }

    private String appendDescription(String existing, String addition) {
        if (addition == null || addition.isBlank()) {
            return existing;
        }
        if (existing == null || existing.isBlank()) {
            return addition;
        }
        return existing + "\n" + addition;
    }

    private void processInventoryForOrder(Order order) {
        if (order.getWarehouseId() == null) {
            // A warehouse is required to receive stock — skip silently if not set.
            log.warn("processInventoryForOrder: skipping order {} — no warehouseId set", order.getId());
            return;
        }

        // Idempotency: update/settle of a COMPLETED purchase re-enters here; and the purchase
        // module's PurchaseOrderInventoryListener may already have received this order.
        if (isPositive(inventoryService.netPurchaseReceivedQty(order.getId()))) {
            log.info("processInventoryForOrder: stock already received for order {}", order.getId());
            return;
        }

        if (order.getLines() != null) {
            for (com.restaurant.pos.order.domain.OrderLine line : order.getLines()) {
                if (line.getProductId() == null) {
                    continue; // skip lines with no product
                }
                // Use the 8-arg overload that accepts an explicit orgId from the order,
                // because TenantContext may not carry the correct branch org during nested
                // transactional calls (see InventoryService.updateStock javadoc).
                inventoryService.updateStock(
                        order.getWarehouseId(),
                        line.getProductId(),
                        line.getVariantId(),
                        line.getQuantity() != null ? line.getQuantity() : java.math.BigDecimal.ONE,
                        "PURCHASE",
                        order.getId(),
                        inventoryService.purchaseUnitCost(order, line),
                        order.getOrgId());
            }
        }
    }

    private void validateNonStockSalesPolicy(Order order) {
        if (order.getOrderType() != null && order.getOrderType() != OrderType.SALE) {
            return;
        }
        if (order.getLines() == null || order.getLines().isEmpty()) {
            return;
        }
        UUID clientId = order.getClientId() != null ? order.getClientId() : TenantContext.getCurrentTenant();
        UUID orgId = order.getOrgId();
        ConfigurationDto config = configurationService.getConfigurationForClientAndBranch(clientId, orgId);
        if (config == null || !config.isInventoryEnabled()) {
            return;
        }
        String policy = config.getNonStockSalesPolicy() != null
                ? config.getNonStockSalesPolicy().trim().toUpperCase()
                : "NONE";

        boolean isBlock = "BLOCK".equalsIgnoreCase(policy);
        boolean isWarn = "WARNING".equalsIgnoreCase(policy) || "WARN".equalsIgnoreCase(policy);

        if (!isBlock && !isWarn) {
            return;
        }

        UUID warehouseId = order.getWarehouseId();
        if (warehouseId == null && orgId != null) {
            warehouseId = inventoryService.findDefaultWarehouse(clientId, orgId)
                    .map(com.restaurant.pos.warehouse.domain.Warehouse::getId)
                    .orElse(null);
        }
        if (warehouseId == null) {
            return;
        }

        List<String> warnings = new ArrayList<>();

        for (com.restaurant.pos.order.domain.OrderLine line : order.getLines()) {
            if (line.getProductId() == null) continue;
            BigDecimal reqQty = line.getQuantity() != null ? line.getQuantity() : BigDecimal.ONE;
            if (reqQty.signum() <= 0) continue;

            Product product = productRepository.findById(line.getProductId()).orElse(null);
            List<com.restaurant.pos.product.domain.ProductRecipe> recipes =
                    product != null ? getActiveRecipes(product) : Collections.emptyList();

            if (recipes.isEmpty()) {
                com.restaurant.pos.inventory.domain.StockSnapshot snapshot = inventoryService.findStockSnapshot(warehouseId, line.getProductId(), line.getVariantId())
                        .orElse(null);
                if (snapshot == null && line.getVariantId() != null) {
                    snapshot = inventoryService.findStockSnapshot(warehouseId, line.getProductId(), null).orElse(null);
                }
                BigDecimal available = snapshot != null && snapshot.getCurrentQuantity() != null ? snapshot.getCurrentQuantity() : BigDecimal.ZERO;
                if (available.compareTo(BigDecimal.ZERO) <= 0 || available.compareTo(reqQty) < 0) {
                    String prodName = line.getProductName() != null ? line.getProductName() : (product != null ? product.getName() : "Item");
                    String msg = "Cannot sell '" + prodName + "' - out of stock (Available: " + available + ", Required: " + reqQty + ").";
                    if (isBlock) {
                        throw new BusinessException(msg);
                    } else {
                        warnings.add("'" + prodName + "' is out of stock (Available: " + available + ", Required: " + reqQty + ")");
                    }
                }
            } else {
                for (com.restaurant.pos.product.domain.ProductRecipe recipe : recipes) {
                    if (!isValidRecipe(recipe)) continue;
                    UUID ingId = recipe.getIngredient().getId();
                    BigDecimal needed = reqQty.multiply(recipe.getQuantity());
                    com.restaurant.pos.inventory.domain.StockSnapshot snapshot = inventoryService.findStockSnapshot(warehouseId, ingId, null).orElse(null);
                    BigDecimal available = snapshot != null && snapshot.getCurrentQuantity() != null ? snapshot.getCurrentQuantity() : BigDecimal.ZERO;
                    if (available.compareTo(BigDecimal.ZERO) <= 0 || available.compareTo(needed) < 0) {
                        String ingName = recipe.getIngredient().getName() != null ? recipe.getIngredient().getName() : "Ingredient";
                        String prodName = line.getProductName() != null ? line.getProductName() : (product != null ? product.getName() : "Item");
                        String msg = "Cannot sell '" + prodName + "' - ingredient '" + ingName + "' is out of stock (Available: " + available + ", Required: " + needed + ").";
                        if (isBlock) {
                            throw new BusinessException(msg);
                        } else {
                            warnings.add("'" + prodName + "' - ingredient '" + ingName + "' is out of stock (Available: " + available + ", Required: " + needed + ")");
                        }
                    }
                }
            }
        }

        if (!warnings.isEmpty()) {
            if (order.getWarnings() == null) {
                order.setWarnings(new ArrayList<>());
            }
            order.getWarnings().addAll(warnings);
            log.warn("Non-stock sales policy warning for order: {}", warnings);

            if (isWarn && !Boolean.TRUE.equals(order.getConfirmStockWarning())) {
                throw new com.restaurant.pos.common.exception.StockWarningException(warnings);
            }
        }
    }

    private void deductStockForSale(Order order) {
        // A MERGED order's items moved to the target order and are deducted with it.
        if (order == null || "MERGED".equalsIgnoreCase(order.getOrderStatus())) {
            return;
        }
        // Idempotency guard: skip if stock was already deducted for this order
        if (Boolean.TRUE.equals(order.getIsStockDeducted())) {
            log.debug("Stock already deducted for order {} — skipping", order.getId());
            return;
        }

        if (order.getLines() == null || order.getLines().isEmpty()) {
            return;
        }

        UUID clientId = order.getClientId() != null
                ? order.getClientId()
                : TenantContext.getCurrentTenant();
        UUID orgId = order.getOrgId();
        UUID warehouseId = order.getWarehouseId();

        if (warehouseId == null) {
            warehouseId = inventoryService.findDefaultWarehouse(clientId, orgId)
                    .map(com.restaurant.pos.warehouse.domain.Warehouse::getId)
                    .orElse(null);
        }

        if (warehouseId == null) {
            log.info("Skipping stock deduction for order {} - no warehouse found",
                    order.getId());
            return;
        }

        if (order.getWarehouseId() == null) {
            order.setWarehouseId(warehouseId);
        }

        for (com.restaurant.pos.order.domain.OrderLine line : order.getLines()) {
            if (line.getProductId() == null) {
                continue;
            }

            BigDecimal soldQty = line.getQuantity() != null
                    ? line.getQuantity()
                    : BigDecimal.ONE;

            if (soldQty.signum() <= 0) {
                continue;
            }

            Product product = productRepository.findById(line.getProductId()).orElse(null);
            List<com.restaurant.pos.product.domain.ProductRecipe> recipes =
                    product != null ? getActiveRecipes(product) : Collections.emptyList();

            if (recipes.isEmpty()) {
                deductStock(warehouseId, line.getProductId(), line.getVariantId(),
                        soldQty, order, orgId, clientId);
                continue;
            }

            UUID variantId = line.getVariantId();

            List<com.restaurant.pos.product.domain.ProductRecipe> variantRecipes = recipes.stream()
                    .filter(r -> r.getVariantOption() != null
                            && variantId != null
                            && variantId.equals(r.getVariantOption().getId()))
                    .toList();

            Set<UUID> overriddenIngredients = variantRecipes.stream()
                    .filter(r -> r.getIngredient() != null)
                    .map(r -> r.getIngredient().getId())
                    .collect(Collectors.toSet());

            for (com.restaurant.pos.product.domain.ProductRecipe recipe : recipes) {
                if (!isValidRecipe(recipe)) {
                    continue;
                }

                boolean isVariantRecipe = recipe.getVariantOption() != null;
                boolean isSelectedVariant = isVariantRecipe
                        && Objects.equals(variantId, recipe.getVariantOption().getId());

                if (isVariantRecipe && !isSelectedVariant) {
                    continue;
                }

                UUID ingredientId = recipe.getIngredient().getId();

                if (!isVariantRecipe && overriddenIngredients.contains(ingredientId)) {
                    continue;
                }

                deductStock(
                        warehouseId,
                        ingredientId,
                        null,
                        soldQty.multiply(recipe.getQuantity()),
                        order,
                        orgId,
                        clientId);
            }
        }

        // Mark stock as deducted and persist
        order.setIsStockDeducted(true);
        orderRepository.save(order);
        log.info("Stock deducted for sale order {}", order.getId());
    }

    private List<com.restaurant.pos.product.domain.ProductRecipe> getActiveRecipes(Product product) {
        return product.getRecipeLines().stream()
                .filter(com.restaurant.pos.product.domain.ProductRecipe::isActive)
                .collect(Collectors.toList());
    }

    private boolean isValidRecipe(com.restaurant.pos.product.domain.ProductRecipe recipe) {
        return recipe.getIngredient() != null
                && recipe.getQuantity() != null
                && recipe.getQuantity().signum() > 0;
    }

    private void deductStock(
            UUID warehouseId,
            UUID stockItemId,
            UUID variantId,
            BigDecimal quantity,
            Order order,
            UUID orgId,
            UUID clientId) {

        try {
            inventoryService.updateStock(
                    warehouseId,
                    stockItemId,
                    variantId,
                    quantity.negate(),
                    "SALE_DEDUCTION",
                    order.getId(),
                    BigDecimal.ZERO,
                    orgId,
                    clientId);

            log.debug("Deducted {} of stock item {} for order {}",
                    quantity, stockItemId, order.getId());

        } catch (Exception e) {
            log.error("Failed to deduct stock item {} for order {}",
                    stockItemId, order.getId(), e);
        }
    }

    boolean hasStockDeductionLedger(UUID orderId) {
        if (orderId == null || stockLedgerRepository == null) {
            return false;
        }
        try {
            List<com.restaurant.pos.inventory.domain.StockLedger> ledgers = stockLedgerRepository.findByReferenceId(orderId);
            return ledgers != null && ledgers.stream()
                    .anyMatch(l -> "SALE_DEDUCTION".equalsIgnoreCase(l.getTransactionType()));
        } catch (Exception ex) {
            log.warn("Failed to check stock ledger for orderId={}", orderId, ex);
            return false;
        }
    }

    void restoreStockForSale(Order order) {
        UUID clientId = order.getClientId() != null
                ? order.getClientId()
                : TenantContext.getCurrentTenant();
        UUID orgId = order.getOrgId();

        // 1. Check if we have exact SALE_DEDUCTION ledger entries recorded for this order
        List<com.restaurant.pos.inventory.domain.StockLedger> ledgers = null;
        try {
            ledgers = stockLedgerRepository.findByReferenceId(order.getId());
        } catch (Exception ex) {
            log.warn("Could not query stock ledgers for orderId={}", order.getId(), ex);
        }

        if (ledgers != null && !ledgers.isEmpty()) {
            boolean alreadyRestored = ledgers.stream()
                    .anyMatch(l -> "SALE_VOID_RESTORE".equalsIgnoreCase(l.getTransactionType()));
            if (alreadyRestored) {
                log.info("Stock for order {} already restored in ledger — skipping duplicate restoration", order.getId());
                return;
            }

            List<com.restaurant.pos.inventory.domain.StockLedger> deductions = ledgers.stream()
                    .filter(l -> "SALE_DEDUCTION".equalsIgnoreCase(l.getTransactionType()))
                    .toList();

            if (!deductions.isEmpty()) {
                log.info("Restoring stock for order {} directly from {} stock ledger deduction entries",
                        order.getId(), deductions.size());
                for (com.restaurant.pos.inventory.domain.StockLedger deduction : deductions) {
                    BigDecimal returnQty = deduction.getQuantityChange() != null
                            ? deduction.getQuantityChange().abs()
                            : BigDecimal.ZERO;
                    if (returnQty.signum() <= 0) continue;

                    UUID effectiveOrg = deduction.getOrgId() != null ? deduction.getOrgId() : orgId;
                    UUID effectiveClient = deduction.getClientId() != null ? deduction.getClientId() : clientId;

                    restoreStock(deduction.getWarehouseId(), deduction.getProductId(), deduction.getVariantId(),
                            returnQty, order, effectiveOrg, effectiveClient);
                }
                return;
            }
        }

        // 2. Fallback: line-by-line / recipe BOM restoration if no ledger entries were found
        if (order.getLines() == null || order.getLines().isEmpty()) {
            return;
        }

        UUID warehouseId = order.getWarehouseId();
        if (warehouseId == null) {
            warehouseId = inventoryService.findDefaultWarehouse(clientId, orgId)
                    .map(com.restaurant.pos.warehouse.domain.Warehouse::getId)
                    .orElse(null);
            if (warehouseId != null) {
                order.setWarehouseId(warehouseId);
            }
        }

        if (warehouseId == null) {
            log.info("Skipping stock restoration for order {} - no warehouse found",
                    order.getId());
            return;
        }

        for (com.restaurant.pos.order.domain.OrderLine line : order.getLines()) {
            if (line.getProductId() == null) {
                continue;
            }

            BigDecimal returnQty = line.getQuantity() != null
                    ? line.getQuantity()
                    : BigDecimal.ONE;

            if (returnQty.signum() <= 0) {
                continue;
            }

            Product product = productRepository.findById(line.getProductId()).orElse(null);
            List<com.restaurant.pos.product.domain.ProductRecipe> recipes =
                    product != null ? getActiveRecipes(product) : Collections.emptyList();

            if (recipes.isEmpty()) {
                restoreStock(warehouseId, line.getProductId(), line.getVariantId(),
                        returnQty, order, orgId, clientId);
                continue;
            }

            UUID variantId = line.getVariantId();

            List<com.restaurant.pos.product.domain.ProductRecipe> variantRecipes = recipes.stream()
                    .filter(r -> r.getVariantOption() != null
                            && variantId != null
                            && variantId.equals(r.getVariantOption().getId()))
                    .toList();

            Set<UUID> overriddenIngredients = variantRecipes.stream()
                    .filter(r -> r.getIngredient() != null)
                    .map(r -> r.getIngredient().getId())
                    .collect(Collectors.toSet());

            for (com.restaurant.pos.product.domain.ProductRecipe recipe : recipes) {
                if (!isValidRecipe(recipe)) {
                    continue;
                }

                boolean isVariantRecipe = recipe.getVariantOption() != null;
                boolean isSelectedVariant = isVariantRecipe
                        && Objects.equals(variantId, recipe.getVariantOption().getId());

                if (isVariantRecipe && !isSelectedVariant) {
                    continue;
                }

                UUID ingredientId = recipe.getIngredient().getId();

                if (!isVariantRecipe && overriddenIngredients.contains(ingredientId)) {
                    continue;
                }

                restoreStock(
                        warehouseId,
                        ingredientId,
                        null,
                        returnQty.multiply(recipe.getQuantity()),
                        order,
                        orgId,
                        clientId);
            }
        }
    }

    private void restoreStock(
            UUID warehouseId,
            UUID stockItemId,
            UUID variantId,
            BigDecimal quantity,
            Order order,
            UUID orgId,
            UUID clientId) {

        try {
            inventoryService.updateStock(
                    warehouseId,
                    stockItemId,
                    variantId,
                    quantity,
                    "SALE_VOID_RESTORE",
                    order.getId(),
                    BigDecimal.ZERO,
                    orgId,
                    clientId);

            log.info("Restored {} of stock item {} for voided order {}",
                    quantity, stockItemId, order.getId());

        } catch (Exception e) {
            log.error("Failed to restore stock item {} for order {}",
                    stockItemId, order.getId(), e);
        }
    }

    private void reverseStockIntakeForPurchase(Order order) {
        if (order.getLines() == null || order.getLines().isEmpty()) {
            return;
        }

        UUID clientId = order.getClientId() != null
                ? order.getClientId()
                : TenantContext.getCurrentTenant();
        UUID orgId = order.getOrgId();
        UUID warehouseId = order.getWarehouseId();

        if (warehouseId == null) {
            warehouseId = inventoryService.findDefaultWarehouse(clientId, orgId)
                    .map(com.restaurant.pos.warehouse.domain.Warehouse::getId)
                    .orElse(null);
        }

        if (warehouseId == null) {
            log.warn("Cannot reverse stock intake for PO {} - no warehouse found", order.getOrderNo());
            return;
        }

        // Only reverse stock that was actually received and not already reversed.
        if (!isPositive(inventoryService.netPurchaseReceivedQty(order.getId()))) {
            log.info("No received stock to reverse for PO {}", order.getOrderNo());
            return;
        }

        for (com.restaurant.pos.order.domain.OrderLine line : order.getLines()) {
            if (line.getProductId() == null) {
                continue;
            }
            BigDecimal qty = line.getQuantity() != null ? line.getQuantity() : BigDecimal.ONE;
            if (qty.signum() <= 0) {
                continue;
            }
            try {
                inventoryService.updateStock(
                        warehouseId,
                        line.getProductId(),
                        line.getVariantId(),
                        qty.negate(),
                        "PURCHASE_VOID",
                        order.getId(),
                        inventoryService.purchaseUnitCost(order, line),
                        orgId);
                log.info("Reversed purchase stock intake {} for item {} in PO {}", qty, line.getProductId(), order.getOrderNo());
            } catch (Exception e) {
                log.error("Failed to reverse purchase stock intake for item {} in PO {}: {}",
                        line.getProductId(), order.getOrderNo(), e.getMessage(), e);
            }
        }
    }

    void publishOrderStatusUpdate(Order order) {
        if (order == null)
            return;

        Runnable publishTask = () -> {
            try {
                String baseOrderNo = order.getOrderNo();
                if (baseOrderNo != null && baseOrderNo.contains("_VOID_")) {
                    baseOrderNo = baseOrderNo.substring(0, baseOrderNo.indexOf("_VOID_"));
                }
                String voidPrefix = baseOrderNo + "_VOID_%";
                List<Order> revisions = orderRepository.findAllRevisionsByOrderNo(order.getClientId(), baseOrderNo,
                        voidPrefix);
                for (Order rev : revisions) {
                }
            } catch (Exception e) {
                log.error("Failed to publish order status update to all revisions", e);
            }
        };

        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()
                && org.springframework.transaction.support.TransactionSynchronizationManager
                        .isActualTransactionActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            publishTask.run();
                        }
                    });
        } else {
            publishTask.run();
        }
    }

    /**
     * Every payment split recorded against this order, including voided payments.
     * Used by revision history, where the payments of a voided revision were voided
     * when the order was revised but still show how that revision was paid.
     */
    public List<com.restaurant.pos.order.dto.PaymentSplitResponseDto> getRevisionPaymentSplits(UUID orderId) {
        List<com.restaurant.pos.order.dto.PaymentSplitResponseDto> out = new ArrayList<>();
        for (Payment p : paymentRepository.findByOrderId(orderId)) {
            List<PaymentSplit> splits = paymentSplitRepository.findByPaymentIdOrderByCreatedAtAsc(p.getId());
            if (splits.isEmpty()) {
                out.add(new com.restaurant.pos.order.dto.PaymentSplitResponseDto(
                        p.getId(), p.getPaymentMethod(), p.getAmountPaid(), p.getReferenceNo()));
            } else {
                for (PaymentSplit s : splits) {
                    out.add(new com.restaurant.pos.order.dto.PaymentSplitResponseDto(
                            s.getId(), s.getPaymentMethod(), s.getAmount(), s.getReferenceNo()));
                }
            }
        }
        return out;
    }

    public List<PaymentSplit> getPaymentSplits(UUID orderId) {
        return paymentRepository.findByOrderId(orderId).stream()
                .filter(p -> "Y".equalsIgnoreCase(p.getIsactive()) && !"VOID".equalsIgnoreCase(p.getDocStatus()))
                .findFirst()
                .map(p -> {
                    List<PaymentSplit> splits = paymentSplitRepository.findByPaymentIdOrderByCreatedAtAsc(p.getId());
                    if (splits.isEmpty() && "MIXED".equalsIgnoreCase(p.getPaymentMethod())) {
                        BigDecimal total = p.getAmountPaid() != null ? p.getAmountPaid() : BigDecimal.ZERO;
                        BigDecimal half = total.divide(BigDecimal.valueOf(2), moneyScale(), RoundingMode.HALF_UP);
                        BigDecimal remaining = total.subtract(half);
                        return List.of(
                                PaymentSplit.builder().paymentId(p.getId()).paymentMethod("CASH").amount(half).build(),
                                PaymentSplit.builder().paymentId(p.getId()).paymentMethod("ONLINE").amount(remaining)
                                        .build());
                    }
                    return splits;
                })
                .orElse(List.of());
    }

    @Transactional(readOnly = true)
    public List<OrderPaymentDto> getOrderPayments(UUID orderId) {
        List<OrderPaymentDto> list = new ArrayList<>();
        Order order = orderRepository.findById(orderId).orElse(null);
        BigDecimal taxAmount = order != null ? order.getTotalTaxAmount() : BigDecimal.ZERO;
        BigDecimal subtotal = order != null ? order.getTotalAmount() : BigDecimal.ZERO;
        BigDecimal grossAmount = order != null ? order.getGrossAmount() : BigDecimal.ZERO;
        BigDecimal discountAmount = order != null ? order.getTotalDiscountAmount() : BigDecimal.ZERO;

        // 1. Direct payments linked via payment.orderId
        List<Payment> directPayments = paymentRepository.findByOrderId(orderId);
        for (Payment p : directPayments) {
            if ("Y".equalsIgnoreCase(p.getIsactive()) && !"VOID".equalsIgnoreCase(p.getDocStatus())
                    && !"VOIDED".equalsIgnoreCase(p.getDocStatus())) {
                BigDecimal effectiveRoundOff = p.getRoundOffAmount() != null ? p.getRoundOffAmount()
                        : (order != null ? order.getRoundOffAmount() : BigDecimal.ZERO);
                String pType = p.getPaymentType() != null ? p.getPaymentType().name() : "INBOUND";
                String pTypeLabel = "INBOUND".equalsIgnoreCase(pType) ? "Customer Payment" : "Vendor Settlement";
                list.add(OrderPaymentDto.builder()
                        .paymentId(p.getId())
                        .referenceNo(p.getReferenceNo())
                        .paymentDate(p.getPaymentDate())
                        .amount(p.getAmountPaid())
                        .roundOffAmount(effectiveRoundOff)
                        .taxAmount(taxAmount)
                        .subtotal(subtotal)
                        .grossAmount(grossAmount)
                        .discountAmount(discountAmount)
                        .type(pType)
                        .paymentType(pType)
                        .paymentTypeLabel(pTypeLabel)
                        .paymentMethod(p.getPaymentMethod())
                        .description(p.getDescription())
                        .createdBy(p.getCreatedBy() != null ? p.getCreatedBy() : (order != null ? order.getCreatedBy() : null))
                        .createdAt(p.getCreatedAt() != null ? p.getCreatedAt() : (p.getPaymentDate() != null ? p.getPaymentDate() : (order != null ? order.getCreatedAt() : null)))
                        .updatedBy(p.getUpdatedBy() != null ? p.getUpdatedBy() : (p.getCreatedBy() != null ? p.getCreatedBy() : (order != null ? order.getUpdatedBy() : null)))
                        .updatedAt(p.getUpdatedAt() != null ? p.getUpdatedAt() : (p.getCreatedAt() != null ? p.getCreatedAt() : (order != null ? order.getUpdatedAt() : null)))
                        .build());
            }
        }

        // 2. Allocated payments linked via payment_allocations table
        List<PaymentAllocation> allocations = paymentAllocationRepository.findByOrderIdAndIsactive(orderId, "Y");
        for (PaymentAllocation alloc : allocations) {
            boolean alreadyAdded = list.stream().anyMatch(dto -> dto.getPaymentId().equals(alloc.getPaymentId()));
            if (!alreadyAdded) {
                paymentRepository.findById(alloc.getPaymentId()).ifPresent(p -> {
                    if ("Y".equalsIgnoreCase(p.getIsactive()) && !"VOID".equalsIgnoreCase(p.getDocStatus())
                            && !"VOIDED".equalsIgnoreCase(p.getDocStatus())) {
                        BigDecimal effectiveRoundOff = p.getRoundOffAmount() != null ? p.getRoundOffAmount()
                                : (order != null ? order.getRoundOffAmount() : BigDecimal.ZERO);
                        String pType = p.getPaymentType() != null ? p.getPaymentType().name() : "INBOUND";
                        String pTypeLabel = "INBOUND".equalsIgnoreCase(pType) ? "Customer Payment"
                                : "Vendor Settlement";
                        list.add(OrderPaymentDto.builder()
                                .paymentId(p.getId())
                                .referenceNo(p.getReferenceNo())
                                .paymentDate(alloc.getAllocationDate())
                                .amount(alloc.getAllocatedAmount())
                                .roundOffAmount(effectiveRoundOff)
                                .taxAmount(taxAmount)
                                .subtotal(subtotal)
                                .grossAmount(grossAmount)
                                .discountAmount(discountAmount)
                                .type(pType)
                                .paymentType(pType)
                                .paymentTypeLabel(pTypeLabel)
                                .paymentMethod(p.getPaymentMethod())
                                .description(p.getDescription())
                                .createdBy(p.getCreatedBy() != null ? p.getCreatedBy() : (order != null ? order.getCreatedBy() : null))
                                .createdAt(p.getCreatedAt() != null ? p.getCreatedAt() : (alloc.getAllocationDate() != null ? alloc.getAllocationDate() : (order != null ? order.getCreatedAt() : null)))
                                .updatedBy(p.getUpdatedBy() != null ? p.getUpdatedBy() : (p.getCreatedBy() != null ? p.getCreatedBy() : (order != null ? order.getUpdatedBy() : null)))
                                .updatedAt(p.getUpdatedAt() != null ? p.getUpdatedAt() : (p.getCreatedAt() != null ? p.getCreatedAt() : (order != null ? order.getUpdatedAt() : null)))
                                .build());
                    }
                });
            }
        }

        list.sort((a, b) -> {
            if (a.getPaymentDate() == null && b.getPaymentDate() == null)
                return 0;
            if (a.getPaymentDate() == null)
                return 1;
            if (b.getPaymentDate() == null)
                return -1;
            return b.getPaymentDate().compareTo(a.getPaymentDate());
        });

        return list;
    }

    private String resolveUserDisplayName(String uidStr) {
        if (uidStr == null || uidStr.isBlank() || "SYSTEM".equalsIgnoreCase(uidStr)) {
            return "SYSTEM";
        }
        Map<String, String> cache = userNameCache.get();
        if (cache.containsKey(uidStr)) {
            return cache.get(uidStr);
        }
        try {
            UUID userId = UUID.fromString(uidStr);
            String name = userRepository.findById(userId)
                    .map(u -> u.getFirstName()
                            + (u.getLastName() != null && !u.getLastName().isBlank() ? " " + u.getLastName() : ""))
                    .orElse(uidStr);
            cache.put(uidStr, name);
            return name;
        } catch (Exception e) {
            return uidStr;
        }
    }

    /**
     * Pre-loads user display names for a list of orders in ONE query, caching them
     * in
     * {@link #userNameCache} so that {@link #resolveUserDisplayName} does not hit
     * the DB
     * per order.
     * <p>
     * Always clear the cache after the batch via {@code userNameCache.clear()}.
     */
    private void warmUserNameCache(List<Order> orders) {
        Map<String, String> cache = userNameCache.get();
        Set<String> uidStrings = new java.util.HashSet<>();
        for (Order o : orders) {
            if (o.getCreatedBy() != null && !o.getCreatedBy().isBlank())
                uidStrings.add(o.getCreatedBy());
            if (o.getUpdatedBy() != null && !o.getUpdatedBy().isBlank())
                uidStrings.add(o.getUpdatedBy());
        }
        List<UUID> uuids = new ArrayList<>();
        for (String uid : uidStrings) {
            if ("SYSTEM".equalsIgnoreCase(uid) || cache.containsKey(uid))
                continue;
            try {
                uuids.add(UUID.fromString(uid));
            } catch (Exception ignored) {
                cache.put(uid, uid);
            }
        }
        if (!uuids.isEmpty()) {
            userRepository.findAllById(uuids).forEach(u -> {
                String name = u.getFirstName()
                        + (u.getLastName() != null && !u.getLastName().isBlank() ? " " + u.getLastName() : "");
                cache.put(u.getId().toString(), name);
            });
        }
    }

    /**
     * Calculates the net eligible amount for loyalty point accrual.
     * <p>
     * Eligible = gross subtotal (sum of line totals before tax)
     * minus item-level discounts
     * minus order-level discount
     * <b>excluding</b>: tax, round-off, delivery/service charges,
     * and any loyalty redemption discount already applied.
     */
    public BigDecimal computeLoyaltyEligibleAmount(Order order) {
        if (order == null)
            return BigDecimal.ZERO;

        // Only sales earn loyalty points (never purchases or expenses)
        if (!isSaleOrder(order)) {
            return BigDecimal.ZERO;
        }

        // A MERGED order's items earn on the target order; counting them here too would double-award.
        if ("MERGED".equalsIgnoreCase(order.getOrderStatus())) {
            return BigDecimal.ZERO;
        }

        // Credit orders do not earn loyalty points — including orders linked to a
        // credit customer that were paid by another method (matches PosSaleCommandService).
        boolean isCredit = Boolean.TRUE.equals(order.getIsCredit())
                || order.getCreditCustomerId() != null
                || "CREDIT".equalsIgnoreCase(order.getPaymentMethod())
                || "CREDIT".equalsIgnoreCase(order.getReference());
        if (isCredit) {
            log.info("Loyalty points earning skipped for credit orderId={}", order.getId());
            return BigDecimal.ZERO;
        }

        BigDecimal gross = BigDecimal.ZERO;
        if (order.getLines() != null && !order.getLines().isEmpty()) {
            gross = order.getLines().stream()
                    .filter(l -> l.getLineTotal() != null)
                    .map(l -> l.getLineTotal())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        } else if (order.getTotalAmount() != null) {
            gross = order.getTotalAmount();
        }

        // Standard order-level discount
        BigDecimal orderDisc = BigDecimal.ZERO;
        if (order.getOrderDiscountValue() != null
                && com.restaurant.pos.order.domain.DiscountSource.LOYALTY != order.getDiscountSource()) {
            if ("PERCENT".equalsIgnoreCase(order.getOrderDiscountType())) {
                orderDisc = gross.multiply(order.getOrderDiscountValue()
                        .divide(BigDecimal.valueOf(100), 8, java.math.RoundingMode.HALF_UP));
            } else {
                orderDisc = order.getOrderDiscountValue();
            }
        }

        // Loyalty redemption discount amount
        BigDecimal loyaltyAmt = order.getLoyaltyAmount() != null ? order.getLoyaltyAmount() : BigDecimal.ZERO;

        // Calculate points strictly on net payment amount
        return gross.subtract(orderDisc).subtract(loyaltyAmt).max(BigDecimal.ZERO);
    }

    /**
     * Redeems loyalty points for a sale inside the order transaction. Any problem throws
     * {@link BusinessException} with a cashier-readable reason, so the order is not saved.
     * The discount on the bill must equal what the points are worth on the server; the client
     * value is never trusted on its own.
     */
    private void applyLoyaltyRedemption(Order order, UUID customerId, Integer points, BigDecimal clientDiscount,
            String paymentMethod) {
        if (points == null || points <= 0) {
            return;
        }
        if (!isSaleOrder(order)) {
            throw new BusinessException("Loyalty points can only be redeemed on sales.");
        }
        boolean isCredit = Boolean.TRUE.equals(order.getIsCredit())
                || "CREDIT".equalsIgnoreCase(paymentMethod)
                || "CREDIT".equalsIgnoreCase(order.getPaymentMethod());
        if (isCredit) {
            throw new BusinessException("Loyalty points cannot be redeemed on credit sales.");
        }
        if (customerId == null) {
            throw new BusinessException("Select a customer to redeem loyalty points.");
        }

        com.restaurant.pos.loyalty.command.RedemptionResult result =
                loyaltyCommandService.redeemPoints(customerId, order.getId(), points);
        if (result.alreadyApplied()) {
            log.info("Loyalty redemption already recorded for orderId={}, skipping", order.getId());
            return;
        }

        BigDecimal serverDiscount = result.discount();
        BigDecimal applied = clientDiscount != null ? clientDiscount : BigDecimal.ZERO;
        // Allow one unit of the last decimal place for client-side rounding.
        BigDecimal tolerance = BigDecimal.ONE.movePointLeft(Math.max(serverDiscount.scale(), 0));
        if (serverDiscount.subtract(applied).abs().compareTo(tolerance) > 0) {
            throw new BusinessException("Loyalty discount mismatch: " + points + " points are worth "
                    + serverDiscount.toPlainString() + ", but " + applied.toPlainString()
                    + " was applied. Please re-apply the points and try again.");
        }
        log.info("Redeemed loyalty points | orderId={} | points={} | customerId={} | discount={}",
                order.getId(), points, customerId, serverDiscount);
    }

    private void publishLoyaltyEventIfApplicable(Order hydrated) {
        if (hydrated == null)
            return;

        boolean isSale = hydrated.getOrderType() == null || hydrated.getOrderType() == OrderType.SALE;
        // Credit sales never earn loyalty points, so only fully paid sales qualify.
        boolean isCompletedAndPaid = "COMPLETED".equalsIgnoreCase(hydrated.getOrderStatus())
                && "PAID".equalsIgnoreCase(hydrated.getPaymentStatus());

        if (!isSale || !isCompletedAndPaid) {
            log.info("Loyalty publish skipped: orderId={} | isSale={} | status={} | paymentStatus={}",
                    hydrated.getId(), isSale, hydrated.getOrderStatus(), hydrated.getPaymentStatus());
            return;
        }

        try {
            ConfigurationDto config = configurationService.getConfigurationForClientAndBranch(hydrated.getClientId(),
                    hydrated.getOrgId());
            if (config != null && !config.isLoyaltyEnabled()) {
                log.info("Loyalty publish skipped (loyalty disabled in settings): orderId={}", hydrated.getId());
                return;
            }
        } catch (Exception ex) {
            log.warn("Failed to check loyalty configuration for orderId={}", hydrated.getId(), ex);
        }

        UUID custId = hydrated.getCustomerId();
        if (custId == null && hydrated.getCustomers() != null && !hydrated.getCustomers().isEmpty()) {
            custId = hydrated.getCustomers().get(0).getId();
        }
        if (custId == null) {
            log.info("Loyalty publish skipped (no customer attached): orderId={}", hydrated.getId());
            return;
        }

        BigDecimal eligible = computeLoyaltyEligibleAmount(hydrated);
        if (eligible == null || eligible.signum() <= 0) {
            log.info("Loyalty publish skipped (nothing eligible, e.g. credit sale): orderId={}", hydrated.getId());
            return;
        }
        log.info("Publishing LoyaltyOrderSettledEvent | orderId={} | customerId={} | eligible={}",
                hydrated.getId(), custId, eligible);

        eventPublisher.publishEvent(new LoyaltyOrderSettledEvent(this, hydrated, custId, eligible));
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
