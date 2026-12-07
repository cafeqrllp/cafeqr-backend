package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.exception.ResourceNotFoundException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.common.util.SecurityUtils;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.dto.OrderMergeRequest;
import com.restaurant.pos.invoice.domain.Invoice;
import com.restaurant.pos.invoice.repository.InvoiceRepository;
import com.restaurant.pos.order.repository.OrderRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Merges one running order (source) into another (target) so the guests get one bill.
 * Active source lines move to the target, the target is recalculated, and the source is closed
 * as MERGED with a pointer to the target. Online-only: offline sync does not replay merges.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderMergeService {

    static final String MERGED = "MERGED";

    /** Orders in these states are not running orders and cannot take part in a merge. */
    private static final Set<String> NOT_MERGEABLE_STATUSES =
            Set.of("CANCELLED", "VOID", MERGED, "COMPLETED", "BILLED");

    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final OrderTableService orderTableService;
    private final InvoiceRepository invoiceRepository;

    @PersistenceContext
    private EntityManager entityManager;

    public record MergeResult(Order target, List<String> warnings) {
    }

    @Transactional
    public MergeResult merge(UUID targetOrderId, OrderMergeRequest request) {
        if (targetOrderId == null || request == null || request.getSourceOrderId() == null) {
            throw new IllegalArgumentException("Target and source orders are required");
        }
        UUID sourceOrderId = request.getSourceOrderId();
        if (targetOrderId.equals(sourceOrderId)) {
            throw new BusinessException("An order cannot be merged into itself.");
        }

        // Lock both rows smallest id first, so a concurrent A-into-B and B-into-A cannot deadlock.
        UUID firstId = targetOrderId.compareTo(sourceOrderId) < 0 ? targetOrderId : sourceOrderId;
        UUID secondId = firstId.equals(targetOrderId) ? sourceOrderId : targetOrderId;
        Order first = lockOrder(firstId);
        Order second = lockOrder(secondId);
        Order target = first.getId().equals(targetOrderId) ? first : second;
        Order source = target == first ? second : first;

        ensureMergeable(target, "target");
        ensureMergeable(source, "source");
        if (!Objects.equals(target.getOrgId(), source.getOrgId())) {
            throw new BusinessException("Orders from different branches cannot be merged.");
        }
        if (request.isKeepSourceTable() && target.getTableId() == null) {
            throw new BusinessException(
                    "Order " + target.getOrderNo() + " has no table to join the other order's tables to.");
        }
        orderService.ensureOrderCanChange(target, "merge");
        orderService.ensureOrderCanChange(source, "merge");
        ensureInvoicesUnpaidOrVoid(target, "target");
        ensureInvoicesUnpaidOrVoid(source, "source");

        List<String> warnings = new ArrayList<>();
        if (hasOrderLevelDiscount(source)) {
            warnings.add("Order-level discount or loyalty on order " + source.getOrderNo()
                    + " was not carried over to order " + target.getOrderNo()
                    + ". Re-apply it on the merged bill if it is still due.");
        }

        int movedLines = moveActiveLines(source, target);
        orderService.recalculateOrderTotals(target);
        // The order_lines trigger already moved item_count in the DB, but both rows are written back
        // in full at commit (Order has no @DynamicUpdate), so the in-memory counts must be right.
        target.setItemCount(activeLineCount(target));
        source.setItemCount(activeLineCount(source));

        // Both orders usually carry an UNPAID invoice (issued at KITCHEN/CONFIRMED). The source's is
        // reversed and voided; the target's is brought up to the merged totals and lines.
        orderService.voidUnpaidLinkedInvoices(source, "Order merged into " + target.getOrderNo());
        orderService.resyncOpenInvoices(target, "Items merged from order " + source.getOrderNo());

        if (request.isKeepSourceTable()) {
            orderTableService.transferTables(source, target);
            orderTableService.occupyAll(target);
        } else {
            orderTableService.releaseAll(source);
        }

        source.setOrderStatus(MERGED);
        source.setMergedIntoOrderId(target.getId());
        Order savedSource = orderRepository.save(source);
        Order savedTarget = orderRepository.save(target);

        orderService.publishOrderStatusUpdate(savedSource);
        orderService.publishOrderStatusUpdate(savedTarget);
        UUID userId = SecurityUtils.getCurrentUserId();
        log.info("order_merge sourceOrderNo={} targetOrderNo={} userId={} sourceOrderId={} targetOrderId={} "
                        + "movedLines={} keepSourceTable={}",
                source.getOrderNo(), target.getOrderNo(), userId, source.getId(), target.getId(),
                movedLines, request.isKeepSourceTable());

        return new MergeResult(orderService.getOrder(savedTarget.getId()), warnings);
    }

    private Order lockOrder(UUID orderId) {
        Order order = orderRepository.findByIdAndClientIdForUpdate(orderId, TenantContext.getCurrentTenant())
                .orElseThrow(() -> new ResourceNotFoundException("Order not found or access denied"));
        UUID activeOrgId = TenantContext.getCurrentOrg();
        if (activeOrgId != null && !activeOrgId.equals(order.getOrgId())) {
            throw new ResourceNotFoundException("Order not found or access denied");
        }
        return order;
    }

    private static void ensureMergeable(Order order, String role) {
        String label = "The " + role + " order " + order.getOrderNo();
        if (order.getOrderType() != OrderType.SALE) {
            throw new BusinessException(label + " is not a sale order and cannot be merged.");
        }
        if (!order.isActive()) {
            throw new BusinessException(label + " is no longer active and cannot be merged.");
        }
        String status = order.getOrderStatus() == null ? "" : order.getOrderStatus().trim().toUpperCase();
        if (NOT_MERGEABLE_STATUSES.contains(status)) {
            throw new BusinessException(label + " is " + status.toLowerCase()
                    + "; only running orders can be merged.");
        }
        String paymentStatus = order.getPaymentStatus() == null ? "" : order.getPaymentStatus().trim().toUpperCase();
        if ("PAID".equals(paymentStatus) || "PARTIAL".equals(paymentStatus)) {
            throw new BusinessException(label + " already has a payment and cannot be merged.");
        }
        if (Boolean.TRUE.equals(order.getIsStockDeducted())) {
            throw new BusinessException(label + " has already deducted stock and cannot be merged.");
        }
    }

    /** Only unpaid or void invoices can follow a merge; anything paid or part-paid blocks it. */
    private void ensureInvoicesUnpaidOrVoid(Order order, String role) {
        for (Invoice invoice : invoiceRepository.findByOrderId(order.getId())) {
            if (isVoid(invoice.getStatus()) || isVoid(invoice.getDocStatus())) {
                continue;
            }
            String status = invoice.getStatus() == null ? "UNPAID" : invoice.getStatus().trim().toUpperCase();
            if (!"UNPAID".equals(status) || Boolean.TRUE.equals(invoice.getIsPaid())) {
                throw new BusinessException("The " + role + " order " + order.getOrderNo() + " has invoice "
                        + invoice.getInvoiceNo() + " that is " + status.toLowerCase()
                        + (Boolean.TRUE.equals(invoice.getIsPaid()) ? " and marked paid" : "")
                        + "; only orders with unpaid invoices can be merged.");
            }
        }
    }

    private static boolean isVoid(String status) {
        return "VOID".equalsIgnoreCase(status) || "VOIDED".equalsIgnoreCase(status);
    }

    private static int activeLineCount(Order order) {
        return order.getLines() == null ? 0 : (int) order.getLines().stream().filter(OrderLine::isActive).count();
    }

    private static boolean hasOrderLevelDiscount(Order order) {
        return isPositive(order.getOrderDiscountValue()) || isPositive(order.getLoyaltyAmount());
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) > 0;
    }

    /**
     * Re-parents every active source line onto the target without letting Hibernate delete it.
     * {@code Order.lines} has {@code orphanRemoval = true}, and Hibernate 6 does not notice that a
     * line removed from one parent's collection was added to another: whether the moved line is
     * deleted then depends on which order is flushed first. So the parent change is flushed while
     * the source collection still holds the lines (no orphan can be detected), and only then are
     * the lines detached from the source list and the source refreshed, which evicts the source
     * collection snapshot that would otherwise report them as orphans.
     * Only the parent changes; every other line field (notes, discounts, KOT history keyed by the
     * line id) stays as it was. Inactive source lines stay on the source order.
     */
    private int moveActiveLines(Order source, Order target) {
        List<OrderLine> moving = source.getLines().stream().filter(OrderLine::isActive).toList();
        if (moving.isEmpty()) {
            return 0;
        }
        for (OrderLine line : moving) {
            target.addLine(line);
        }
        orderRepository.flush();

        Set<OrderLine> moved = Collections.newSetFromMap(new IdentityHashMap<>());
        moved.addAll(moving);
        source.getLines().removeIf(moved::contains);
        entityManager.refresh(source);
        return moving.size();
    }
}
