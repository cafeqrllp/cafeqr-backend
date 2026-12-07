package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.exception.ResourceNotFoundException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.invoice.domain.Invoice;
import com.restaurant.pos.invoice.repository.InvoiceRepository;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.dto.OrderMergeRequest;
import com.restaurant.pos.order.repository.OrderRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderMergeServiceTest {

    private OrderRepository orderRepository;
    private OrderService orderService;
    private OrderTableService orderTableService;
    private EntityManager entityManager;
    private InvoiceRepository invoiceRepository;
    private OrderMergeService service;
    private UUID clientId;
    private UUID orgId;
    private Order target;
    private Order source;
    private int lineSeq;

    @BeforeEach
    void setUp() {
        clientId = UUID.randomUUID();
        orgId = UUID.randomUUID();
        TenantContext.setCurrentTenant(clientId);
        TenantContext.setCurrentOrg(orgId);
        orderRepository = mock(OrderRepository.class);
        orderService = mock(OrderService.class);
        orderTableService = mock(OrderTableService.class);
        entityManager = mock(EntityManager.class);
        invoiceRepository = mock(InvoiceRepository.class);
        service = new OrderMergeService(orderRepository, orderService, orderTableService, invoiceRepository);
        ReflectionTestUtils.setField(service, "entityManager", entityManager);

        target = order("ORD-T");
        target.addLine(line("Tea", "Y"));
        target.addLine(line("Coffee", "Y"));
        source = order("ORD-S");
        source.addLine(line("Burger", "Y"));
        source.addLine(line("Fries", "Y"));
        source.addLine(line("Cola", "Y"));
        source.addLine(line("Voided soup", "N"));

        stubLock(target);
        stubLock(source);
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderService.getOrder(target.getId())).thenReturn(target);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Order order(String orderNo) {
        Order order = Order.builder()
                .id(UUID.randomUUID())
                .orderNo(orderNo)
                .orderType(OrderType.SALE)
                .orderStatus("CONFIRMED")
                .paymentStatus("PENDING")
                .isStockDeducted(false)
                .isactive("Y")
                .tableId(UUID.randomUUID())
                .tableNumber("T-" + orderNo)
                .lines(new ArrayList<>())
                .build();
        order.setClientId(clientId);
        order.setOrgId(orgId);
        return order;
    }

    private OrderLine line(String name, String isactive) {
        return OrderLine.builder()
                .id(UUID.randomUUID())
                .productId(UUID.randomUUID())
                .productName(name)
                .categoryName("Food")
                .quantity(BigDecimal.valueOf(2))
                .unitPrice(BigDecimal.valueOf(100 + (++lineSeq)))
                .taxRate(BigDecimal.valueOf(5))
                .taxAmount(BigDecimal.valueOf(10))
                .discountAmount(BigDecimal.ONE)
                .manualDiscountAmount(BigDecimal.ONE)
                .manualDiscountPercent(BigDecimal.ZERO)
                .allocatedOrderDiscount(BigDecimal.ZERO)
                .lineTotal(BigDecimal.valueOf(200))
                .description("no onions, KOT sent")
                .isactive(isactive)
                .createdAt(LocalDateTime.now().minusMinutes(lineSeq))
                .createdBy(UUID.randomUUID())
                .build();
    }

    private void stubLock(Order order) {
        when(orderRepository.findByIdAndClientIdForUpdate(order.getId(), clientId)).thenReturn(Optional.of(order));
    }

    private OrderMergeRequest request(boolean keepSourceTable) {
        OrderMergeRequest request = new OrderMergeRequest();
        request.setSourceOrderId(source.getId());
        request.setKeepSourceTable(keepSourceTable);
        return request;
    }

    private List<OrderLine> activeLines(Order order) {
        return order.getLines().stream().filter(OrderLine::isActive).toList();
    }

    @Test
    void merge_movesAllActiveLinesToTarget_andRecalculatesTotals() {
        List<OrderLine> targetLines = List.copyOf(target.getLines());
        List<OrderLine> movingLines = activeLines(source);

        OrderMergeService.MergeResult result = service.merge(target.getId(), request(false));

        assertThat(target.getLines()).hasSize(targetLines.size() + movingLines.size());
        assertThat(target.getLines()).containsAll(targetLines).containsAll(movingLines);
        assertThat(movingLines).allSatisfy(line -> assertThat(line.getOrder()).isSameAs(target));
        verify(orderService, times(1)).recalculateOrderTotals(target);
        verify(orderService, never()).recalculateOrderTotals(source);
        assertThat(result.target()).isSameAs(target);
        verify(orderRepository).save(target);
    }

    @Test
    void merge_savesTargetWithItsActiveLineCount_notTheStalePreMergeCount() {
        // The DB trigger moves item_count when order_lines.order_id changes, but the target entity
        // is dirty (recalculated) and Order has no @DynamicUpdate, so the commit-time UPDATE writes
        // the in-memory item_count. It must therefore already be the post-merge active line count.
        target.setItemCount(2);
        source.setItemCount(3);
        List<Integer> targetCountAtSave = new ArrayList<>();
        List<Integer> sourceCountAtSave = new ArrayList<>();
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order saved = inv.getArgument(0);
            (saved == target ? targetCountAtSave : sourceCountAtSave).add(saved.getItemCount());
            return saved;
        });

        service.merge(target.getId(), request(false));

        assertThat(targetCountAtSave).containsExactly(5);
        // The source keeps only its inactive line, so it no longer counts any item.
        assertThat(sourceCountAtSave).containsExactly(0);
    }

    @Test
    void merge_marksSourceMergedWithPointer() {
        OrderLine inactive = source.getLines().stream().filter(l -> !l.isActive()).findFirst().orElseThrow();
        List<OrderLine> movingLines = activeLines(source);

        service.merge(target.getId(), request(false));

        assertThat(source.getOrderStatus()).isEqualTo("MERGED");
        assertThat(source.getMergedIntoOrderId()).isEqualTo(target.getId());
        // Active lines are gone from the source; the inactive (voided) line stays where it was.
        assertThat(source.getLines()).containsExactly(inactive);
        assertThat(source.getLines()).doesNotContainAnyElementsOf(movingLines);
        assertThat(inactive.getOrder()).isSameAs(source);
        assertThat(target.getLines()).doesNotContain(inactive);
        verify(orderRepository).save(source);
    }

    @Test
    void merge_neverDeletesALine_reparentsAndFlushesBeforeDetachingFromSource() {
        List<OrderLine> movingLines = activeLines(source);
        int totalLinesBefore = target.getLines().size() + source.getLines().size();
        List<Boolean> sourceStillHeldLinesAtFlush = new ArrayList<>();
        List<Boolean> parentWasTargetAtFlush = new ArrayList<>();
        doAnswer(inv -> {
            // orphanRemoval = true on Order.lines: at the flush that writes the new order_id the
            // source collection must still contain every moved line, so Hibernate sees no orphan.
            sourceStillHeldLinesAtFlush.add(source.getLines().containsAll(movingLines));
            parentWasTargetAtFlush.add(movingLines.stream().allMatch(l -> l.getOrder() == target));
            return null;
        }).when(orderRepository).flush();

        service.merge(target.getId(), request(false));

        assertThat(sourceStillHeldLinesAtFlush).containsExactly(true);
        assertThat(parentWasTargetAtFlush).containsExactly(true);
        // After the flush the source is refreshed so its stale collection snapshot (the one that
        // would make Hibernate delete the moved lines as orphans) is evicted.
        InOrder order = inOrder(orderRepository, entityManager, orderService);
        order.verify(orderRepository).flush();
        order.verify(entityManager).refresh(source);
        order.verify(orderService).recalculateOrderTotals(target);
        verify(entityManager, never()).remove(any());
        verify(orderRepository, never()).delete(any(Order.class));
        verify(orderRepository, never()).deleteAll(any(Iterable.class));
        verify(orderRepository, never()).deleteById(any());
        // No line is lost: target + source still hold every line exactly once.
        assertThat(target.getLines().size() + source.getLines().size()).isEqualTo(totalLinesBefore);
    }

    @Test
    void merge_preservesEveryLineFieldExceptTheParent() {
        OrderLine moving = activeLines(source).get(0);
        OrderLine snapshot = new OrderLine();
        BeanUtils.copyProperties(moving, snapshot, "order");

        service.merge(target.getId(), request(false));

        assertThat(moving).usingRecursiveComparison().ignoringFields("order").isEqualTo(snapshot);
        assertThat(moving.getOrder()).isSameAs(target);
    }

    @Test
    void merge_rejectsSelfMerge() {
        OrderMergeRequest request = new OrderMergeRequest();
        request.setSourceOrderId(target.getId());

        assertThatThrownBy(() -> service.merge(target.getId(), request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("itself");
        verify(orderRepository, never()).findByIdAndClientIdForUpdate(any(), any());
        verifyNoInteractions(orderService, orderTableService);
    }

    static Stream<Arguments> blockedOrders() {
        Consumer<Order> paid = o -> o.setPaymentStatus("PAID");
        Consumer<Order> partPaid = o -> o.setPaymentStatus("PARTIAL");
        Consumer<Order> cancelled = o -> o.setOrderStatus("CANCELLED");
        Consumer<Order> voided = o -> o.setOrderStatus("VOID");
        Consumer<Order> merged = o -> o.setOrderStatus("MERGED");
        Consumer<Order> completed = o -> o.setOrderStatus("COMPLETED");
        Consumer<Order> billed = o -> o.setOrderStatus("BILLED");
        Consumer<Order> stockDeducted = o -> o.setIsStockDeducted(true);
        Consumer<Order> purchase = o -> o.setOrderType(OrderType.PURCHASE);
        Consumer<Order> inactive = o -> o.setIsactive("N");
        return Stream.of(
                Arguments.of("source paid", true, paid),
                Arguments.of("target paid", false, paid),
                Arguments.of("source part paid", true, partPaid),
                Arguments.of("target part paid", false, partPaid),
                Arguments.of("source cancelled", true, cancelled),
                Arguments.of("target cancelled", false, cancelled),
                Arguments.of("source void", true, voided),
                Arguments.of("target void", false, voided),
                Arguments.of("source already merged", true, merged),
                Arguments.of("target already merged", false, merged),
                Arguments.of("source completed", true, completed),
                Arguments.of("target billed", false, billed),
                Arguments.of("source billed", true, billed),
                Arguments.of("source stock deducted", true, stockDeducted),
                Arguments.of("target stock deducted", false, stockDeducted),
                Arguments.of("source not a sale", true, purchase),
                Arguments.of("target not a sale", false, purchase),
                Arguments.of("source inactive revision", true, inactive));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("blockedOrders")
    void merge_rejectsPaidPartPaidCancelledOrStockDeductedOrders(String name, boolean onSource,
                                                                  Consumer<Order> mutation) {
        mutation.accept(onSource ? source : target);
        int targetLines = target.getLines().size();
        int sourceLines = source.getLines().size();

        assertThatThrownBy(() -> service.merge(target.getId(), request(true)))
                .isInstanceOf(BusinessException.class);

        assertThat(target.getLines()).hasSize(targetLines);
        assertThat(source.getLines()).hasSize(sourceLines);
        assertThat(source.getMergedIntoOrderId()).isNull();
        verify(orderService, never()).recalculateOrderTotals(any());
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(orderTableService);
    }

    @Test
    void merge_rejectsDifferentBranch() {
        TenantContext.setCurrentOrg(null); // all-branch selection: lookups are client-scoped only
        source.setOrgId(UUID.randomUUID());

        assertThatThrownBy(() -> service.merge(target.getId(), request(false)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("branch");
        verify(orderService, never()).recalculateOrderTotals(any());
        verify(orderRepository, never()).save(any());
    }

    @Test
    void merge_rejectsOrderOutsideTheActiveBranch() {
        source.setOrgId(UUID.randomUUID()); // active branch is orgId

        assertThatThrownBy(() -> service.merge(target.getId(), request(false)))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void merge_rejectsOrderOfAnotherTenant() {
        when(orderRepository.findByIdAndClientIdForUpdate(source.getId(), clientId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.merge(target.getId(), request(false)))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void merge_keepSourceTableTrue_linksSourceTablesToTarget() {
        service.merge(target.getId(), request(true));

        verify(orderTableService).transferTables(source, target);
        verify(orderTableService).occupyAll(target);
        verify(orderTableService, never()).releaseAll(any());
    }

    @Test
    void merge_keepSourceTableTrue_rejectedWhenTargetHasNoTable() {
        target.setTableId(null);
        target.setTableNumber(null);

        assertThatThrownBy(() -> service.merge(target.getId(), request(true)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("table");
        verify(orderRepository, never()).save(any());
    }

    @Test
    void merge_keepSourceTableFalse_freesSourceTables() {
        service.merge(target.getId(), request(false));

        verify(orderTableService).releaseAll(source);
        verify(orderTableService, never()).transferTables(any(), any());
    }

    @Test
    void merge_warnsWhenSourceHasOrderLevelDiscount() {
        source.setOrderDiscountType("PERCENT");
        source.setOrderDiscountValue(BigDecimal.TEN);

        OrderMergeService.MergeResult result = service.merge(target.getId(), request(false));

        assertThat(result.warnings()).hasSize(1);
        assertThat(result.warnings().get(0)).contains("ORD-S").containsIgnoringCase("discount");
        // The target keeps its own order-level settings; the source's are not copied over.
        assertThat(target.getOrderDiscountValue()).isNull();
    }

    @Test
    void merge_warnsWhenSourceHasLoyaltyAmount() {
        source.setLoyaltyAmount(BigDecimal.valueOf(50));

        assertThat(service.merge(target.getId(), request(false)).warnings()).hasSize(1);
        assertThat(target.getLoyaltyAmount()).isNull();
    }

    @Test
    void merge_noWarningsWithoutSourceOrderLevelDiscount() {
        source.setOrderDiscountValue(BigDecimal.ZERO);

        assertThat(service.merge(target.getId(), request(false)).warnings()).isEmpty();
    }

    @Test
    void merge_locksOrdersInIdOrder() {
        UUID smaller = target.getId().compareTo(source.getId()) < 0 ? target.getId() : source.getId();
        UUID larger = smaller.equals(target.getId()) ? source.getId() : target.getId();

        service.merge(target.getId(), request(false));

        InOrder order = inOrder(orderRepository);
        order.verify(orderRepository).findByIdAndClientIdForUpdate(smaller, clientId);
        order.verify(orderRepository).findByIdAndClientIdForUpdate(larger, clientId);
    }

    @Test
    void merge_locksOrdersInIdOrder_whicheverSideIsSmaller() {
        // Same pair merged the other way round must take the locks in the same sequence.
        Order swapTarget = source;
        source = target;
        target = swapTarget;
        when(orderService.getOrder(target.getId())).thenReturn(target);
        UUID smaller = target.getId().compareTo(source.getId()) < 0 ? target.getId() : source.getId();
        UUID larger = smaller.equals(target.getId()) ? source.getId() : target.getId();

        service.merge(target.getId(), request(false));

        InOrder order = inOrder(orderRepository);
        order.verify(orderRepository).findByIdAndClientIdForUpdate(smaller, clientId);
        order.verify(orderRepository).findByIdAndClientIdForUpdate(larger, clientId);
    }

    @Test
    void merge_publishesBothOrders() {
        service.merge(target.getId(), request(false));

        verify(orderService).publishOrderStatusUpdate(source);
        verify(orderService).publishOrderStatusUpdate(target);
    }

    // ── Invoices (both orders usually have an UNPAID invoice from KITCHEN/CONFIRMED) ──

    private Invoice invoice(Order order, String status, boolean paid) {
        Invoice invoice = Invoice.builder().orderId(order.getId()).status(status).isPaid(paid)
                .totalAmount(BigDecimal.valueOf(500)).amountDue(paid ? BigDecimal.ZERO : BigDecimal.valueOf(500))
                .build();
        invoice.setId(UUID.randomUUID());
        return invoice;
    }

    @Test
    void merge_voidsTheSourceInvoiceAndResyncsTheTargetInvoice_afterRecalculation() {
        when(invoiceRepository.findByOrderId(source.getId())).thenReturn(List.of(invoice(source, "UNPAID", false)));
        when(invoiceRepository.findByOrderId(target.getId())).thenReturn(List.of(invoice(target, "UNPAID", false)));

        service.merge(target.getId(), request(false));

        InOrder order = inOrder(orderService);
        order.verify(orderService).recalculateOrderTotals(target);
        order.verify(orderService).voidUnpaidLinkedInvoices(source, "Order merged into ORD-T");
        order.verify(orderService).resyncOpenInvoices(target, "Items merged from order ORD-S");
    }

    static Stream<Arguments> blockingInvoices() {
        return Stream.of(
                Arguments.of("source PAID invoice", true, "PAID", true),
                Arguments.of("source PARTIAL invoice", true, "PARTIAL", false),
                Arguments.of("source UNPAID but isPaid", true, "UNPAID", true),
                Arguments.of("target PAID invoice", false, "PAID", true),
                Arguments.of("target PARTIAL invoice", false, "PARTIAL", false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("blockingInvoices")
    void merge_rejectsWhenAnInvoiceIsNotUnpaidOrVoid(String label, boolean onSource, String status, boolean paid) {
        Order owner = onSource ? source : target;
        Order other = onSource ? target : source;
        when(invoiceRepository.findByOrderId(owner.getId())).thenReturn(List.of(invoice(owner, status, paid)));
        when(invoiceRepository.findByOrderId(other.getId())).thenReturn(List.of(invoice(other, "VOID", false)));
        int targetLinesBefore = target.getLines().size();

        assertThatThrownBy(() -> service.merge(target.getId(), request(false)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(owner.getOrderNo())
                .hasMessageContaining("invoice");

        assertThat(target.getLines()).hasSize(targetLinesBefore);
        verify(orderRepository, never()).flush();
        verify(orderService, never()).voidUnpaidLinkedInvoices(any(), any());
        verify(orderService, never()).resyncOpenInvoices(any(), any());
    }
}
