package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.ResourceNotFoundException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.expense.domain.Expense;
import com.restaurant.pos.expense.repository.ExpenseRepository;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.Payment;
import com.restaurant.pos.order.dto.report.PaymentRevisionDto;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.order.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Revision history of a payment, for the payment popup (sales, purchase, expense and credit settlements).
 *
 * <p>How the versions of a payment are found depends on how it gets replaced:</p>
 * <ul>
 *   <li>Credit settlements: an edit voids the payment and creates a replacement linked through
 *       {@code revisedFromPaymentId}; the chain is followed in both directions.</li>
 *   <li>Expense payments: an expense revision voids the old expense and creates a new one pointing at it
 *       ({@code originalExpenseId}); payments of every expense in that chain are the versions.</li>
 *   <li>Order payments (sales and purchase): an order revision voids the payments of the old order
 *       revision; payments of every revision of the same order number are the versions.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PaymentRevisionService {

    private static final int MAX_CHAIN = 100;

    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final ExpenseRepository expenseRepository;

    public List<PaymentRevisionDto> getRevisions(UUID paymentId) {
        UUID clientId = TenantContext.getCurrentTenant();
        Payment payment = paymentRepository.findById(paymentId)
                .filter(p -> Objects.equals(p.getClientId(), clientId))
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));

        Map<UUID, Payment> versions = new LinkedHashMap<>();
        if (payment.getCreditCustomerId() != null || payment.getRevisedFromPaymentId() != null) {
            collectLinkedChain(payment, clientId, versions);
        } else if (payment.getExpenseId() != null) {
            collectExpenseChain(payment, versions);
        } else if (payment.getOrderId() != null) {
            collectOrderChain(payment, clientId, versions);
        }
        versions.putIfAbsent(payment.getId(), payment);

        List<Payment> ordered = versions.values().stream()
                .sorted(Comparator
                        .comparing(Payment::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Payment::getPaymentDate, Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.toList());

        List<PaymentRevisionDto> result = new ArrayList<>();
        int rev = 1;
        for (Payment p : ordered) {
            boolean voided = isVoid(p);
            result.add(PaymentRevisionDto.builder()
                    .id(p.getId())
                    .revisionNumber(rev++)
                    .referenceNo(stripVoidSuffix(p.getReferenceNo()))
                    .paymentMethod(p.getPaymentMethod())
                    .amount(p.getAmountPaid())
                    .paymentDate(p.getPaymentDate())
                    .status(voided ? "VOID" : "ACTIVE")
                    .current(!voided)
                    .description(p.getDescription())
                    .createdBy(p.getCreatedBy())
                    .updatedBy(p.getUpdatedBy())
                    .createdAt(p.getCreatedAt())
                    .updatedAt(p.getUpdatedAt())
                    .build());
        }
        return result;
    }

    private void collectLinkedChain(Payment start, UUID clientId, Map<UUID, Payment> out) {
        // Up: the payments this one replaced.
        Payment cur = start;
        int guard = 0;
        while (cur != null && guard++ < MAX_CHAIN) {
            out.putIfAbsent(cur.getId(), cur);
            UUID prev = cur.getRevisedFromPaymentId();
            cur = prev == null ? null : paymentRepository.findById(prev)
                    .filter(p -> Objects.equals(p.getClientId(), clientId)).orElse(null);
        }
        // Down: the payments that replaced this one.
        Deque<Payment> queue = new ArrayDeque<>(List.of(start));
        guard = 0;
        while (!queue.isEmpty() && guard++ < MAX_CHAIN) {
            Payment p = queue.poll();
            for (Payment child : paymentRepository.findByClientIdAndRevisedFromPaymentId(clientId, p.getId())) {
                if (out.putIfAbsent(child.getId(), child) == null) {
                    queue.add(child);
                }
            }
        }
    }

    private void collectExpenseChain(Payment payment, Map<UUID, Payment> out) {
        Set<UUID> expenseIds = new LinkedHashSet<>();
        // Up to the first version of the expense.
        UUID cursor = payment.getExpenseId();
        int guard = 0;
        while (cursor != null && expenseIds.add(cursor) && guard++ < MAX_CHAIN) {
            cursor = expenseRepository.findById(cursor).map(Expense::getOriginalExpenseId).orElse(null);
        }
        // Down through every later revision.
        Deque<UUID> queue = new ArrayDeque<>(expenseIds);
        guard = 0;
        while (!queue.isEmpty() && guard++ < MAX_CHAIN) {
            for (Expense child : expenseRepository.findByOriginalExpenseId(queue.poll())) {
                if (expenseIds.add(child.getId())) {
                    queue.add(child.getId());
                }
            }
        }
        for (UUID expenseId : expenseIds) {
            paymentRepository.findByExpenseId(expenseId).forEach(p -> out.putIfAbsent(p.getId(), p));
        }
    }

    private void collectOrderChain(Payment payment, UUID clientId, Map<UUID, Payment> out) {
        Order order = orderRepository.findById(payment.getOrderId()).orElse(null);
        if (order == null) {
            return;
        }
        String baseOrderNo = stripVoidSuffix(order.getOrderNo());
        List<UUID> orderIds = orderRepository.findAllRevisionsByOrderNo(clientId, baseOrderNo, baseOrderNo + "_VOID_%")
                .stream().map(Order::getId).collect(Collectors.toList());
        if (orderIds.isEmpty()) {
            orderIds = List.of(order.getId());
        }
        paymentRepository.findByOrderIdIn(orderIds).forEach(p -> out.putIfAbsent(p.getId(), p));
    }

    private boolean isVoid(Payment p) {
        return "N".equalsIgnoreCase(p.getIsactive())
                || "VOID".equalsIgnoreCase(p.getDocStatus())
                || "VOIDED".equalsIgnoreCase(p.getDocStatus());
    }

    private String stripVoidSuffix(String value) {
        if (value == null) {
            return null;
        }
        int idx = value.indexOf("_VOID_");
        return idx >= 0 ? value.substring(0, idx) : value;
    }
}
