package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderTable;
import com.restaurant.pos.order.repository.OrderTableRepository;
import com.restaurant.pos.table.domain.RestaurantTable;
import com.restaurant.pos.table.repository.RestaurantTableRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderTableServiceTest {

    private OrderTableRepository orderTableRepository;
    private RestaurantTableRepository tableRepository;
    private OrderTableService service;
    private UUID clientId;
    private UUID orgId;
    private Order order;
    private int tableSeq;

    @BeforeEach
    void setUp() {
        clientId = UUID.randomUUID();
        orgId = UUID.randomUUID();
        TenantContext.setCurrentTenant(clientId);
        TenantContext.setCurrentOrg(orgId);
        orderTableRepository = mock(OrderTableRepository.class);
        tableRepository = mock(RestaurantTableRepository.class);
        service = new OrderTableService(orderTableRepository, tableRepository);
        order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrgId(orgId);
        order.setOrderStatus("CONFIRMED");
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private RestaurantTable table(String status) {
        RestaurantTable t = RestaurantTable.builder().id(UUID.randomUUID()).clientId(clientId).orgId(orgId)
                .tableNumber("T" + (++tableSeq)).status(status).build();
        when(tableRepository.findByIdAndClientIdAndOrgId(t.getId(), clientId, orgId)).thenReturn(Optional.of(t));
        return t;
    }

    private OrderTable row(UUID tableId, boolean primary) {
        return OrderTable.builder().id(UUID.randomUUID()).orderId(order.getId()).tableId(tableId).primary(primary)
                .build();
    }

    @Test
    void linkTable_marksTableOccupiedAndStoresNonPrimaryRow() {
        RestaurantTable t = table("AVAILABLE");

        RestaurantTable result = service.linkTable(order, t.getId());

        assertThat(result.getStatus()).isEqualTo("OCCUPIED");
        ArgumentCaptor<OrderTable> captor = ArgumentCaptor.forClass(OrderTable.class);
        verify(orderTableRepository).saveAndFlush(captor.capture());
        OrderTable saved = captor.getValue();
        assertThat(saved.isPrimary()).isFalse();
        assertThat(saved.getOrderId()).isEqualTo(order.getId());
        assertThat(saved.getTableId()).isEqualTo(t.getId());
        assertThat(saved.getClientId()).isEqualTo(clientId);
        assertThat(saved.getOrgId()).isEqualTo(orgId);
        verify(tableRepository).save(t);
    }

    @Test
    void linkTable_rejectsTableThatIsNotAvailable() {
        RestaurantTable t = table("OCCUPIED");

        assertThatThrownBy(() -> service.linkTable(order, t.getId()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("is currently OCCUPIED");
        verify(orderTableRepository, never()).saveAndFlush(any());
    }

    @Test
    void linkTable_translatesUniqueViolationIntoBusinessException() {
        RestaurantTable t = table("AVAILABLE");
        when(orderTableRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("dup"));

        assertThatThrownBy(() -> service.linkTable(order, t.getId()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("is currently");
        verify(tableRepository, never()).save(any());
    }

    @Test
    void unlinkTable_rejectsPrimaryTable() {
        UUID tableId = UUID.randomUUID();
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()))
                .thenReturn(List.of(row(tableId, true)));

        assertThatThrownBy(() -> service.unlinkTable(order, tableId))
                .isInstanceOf(BusinessException.class);
        verify(orderTableRepository, never()).save(any());
    }

    @Test
    void unlinkTable_rejectsTableNotOnOrder() {
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId())).thenReturn(List.of());

        assertThatThrownBy(() -> service.unlinkTable(order, UUID.randomUUID()))
                .isInstanceOf(BusinessException.class);
        verify(orderTableRepository, never()).save(any());
    }

    @Test
    void unlinkTable_releasesLinkedTable() {
        RestaurantTable t = table("OCCUPIED");
        OrderTable link = row(t.getId(), false);
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId())).thenReturn(List.of(link));

        service.unlinkTable(order, t.getId());

        assertThat(link.getReleasedAt()).isNotNull();
        assertThat(t.getStatus()).isEqualTo("AVAILABLE");
    }

    @Test
    void releaseAll_freesEveryLinkedTable() {
        RestaurantTable a = table("OCCUPIED");
        RestaurantTable b = table("OCCUPIED");
        OrderTable ra = row(a.getId(), true);
        OrderTable rb = row(b.getId(), false);
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId())).thenReturn(List.of(ra, rb));

        service.releaseAll(order);

        assertThat(ra.getReleasedAt()).isNotNull();
        assertThat(rb.getReleasedAt()).isNotNull();
        assertThat(a.getStatus()).isEqualTo("AVAILABLE");
        assertThat(b.getStatus()).isEqualTo("AVAILABLE");
    }

    @Test
    void replacePrimary_updatesOnlyThePrimaryRow() {
        RestaurantTable newTable = table("OCCUPIED");
        UUID linkedId = UUID.randomUUID();
        OrderTable primary = row(UUID.randomUUID(), true);
        OrderTable linked = row(linkedId, false);
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()))
                .thenReturn(List.of(primary, linked));

        service.replacePrimary(order, newTable);

        assertThat(primary.getTableId()).isEqualTo(newTable.getId());
        assertThat(linked.getTableId()).isEqualTo(linkedId);
        verify(orderTableRepository).save(primary);
        verify(orderTableRepository, never()).save(linked);
    }

    @Test
    void linkedTableIds_includesPrimaryAndLinked() {
        UUID p = UUID.randomUUID();
        UUID l = UUID.randomUUID();
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()))
                .thenReturn(List.of(row(p, true), row(l, false)));

        assertThat(service.linkedTableIds(order.getId())).containsExactlyInAnyOrder(p, l);
    }

    @Test
    void occupyAll_marksBilledWhenOrderBilled() {
        RestaurantTable a = table("AVAILABLE");
        order.setOrderStatus("BILLED");
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()))
                .thenReturn(List.of(row(a.getId(), true)));

        service.occupyAll(order);

        assertThat(a.getStatus()).isEqualTo("BILLED");
    }

    @Test
    void transferLinks_movesOpenRowsToTheNewOrder() {
        Order revision = new Order();
        revision.setId(UUID.randomUUID());
        OrderTable primary = row(UUID.randomUUID(), true);
        OrderTable linked = row(UUID.randomUUID(), false);
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()))
                .thenReturn(List.of(primary, linked));

        service.transferLinks(order.getId(), revision);

        assertThat(primary.getOrderId()).isEqualTo(revision.getId());
        assertThat(linked.getOrderId()).isEqualTo(revision.getId());
        verify(orderTableRepository).save(primary);
        verify(orderTableRepository).save(linked);
    }

    @Test
    void transferTables_movesSourceRowsToTargetAsNonPrimary_andLeavesTargetPrimaryAlone() {
        Order target = new Order();
        target.setId(UUID.randomUUID());
        target.setOrgId(orgId);
        OrderTable targetPrimary = OrderTable.builder().id(UUID.randomUUID()).orderId(target.getId())
                .tableId(UUID.randomUUID()).primary(true).build();
        OrderTable sourcePrimary = row(UUID.randomUUID(), true);
        OrderTable sourceLinked = row(UUID.randomUUID(), false);
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId()))
                .thenReturn(List.of(sourcePrimary, sourceLinked));
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(target.getId()))
                .thenReturn(List.of(targetPrimary));

        service.transferTables(order, target);

        assertThat(sourcePrimary.getOrderId()).isEqualTo(target.getId());
        assertThat(sourceLinked.getOrderId()).isEqualTo(target.getId());
        assertThat(sourcePrimary.isPrimary()).isFalse();
        assertThat(sourceLinked.isPrimary()).isFalse();
        assertThat(sourcePrimary.getReleasedAt()).isNull();
        verify(orderTableRepository).save(sourcePrimary);
        verify(orderTableRepository).save(sourceLinked);
        assertThat(targetPrimary.isPrimary()).isTrue();
        assertThat(targetPrimary.getOrderId()).isEqualTo(target.getId());
        verify(orderTableRepository, never()).save(targetPrimary);
        // Rows are re-pointed, never re-created: no availability check and no table status flip here.
        verify(orderTableRepository, never()).saveAndFlush(any());
        verify(tableRepository, never()).save(any());
    }

    @Test
    void linkedTablesByOrderId_loadsLinksAndNumbersInBulkWithPrimaryFirst() {
        RestaurantTable first = table("OCCUPIED");
        RestaurantTable second = table("OCCUPIED");
        OrderTable linked = row(second.getId(), false);
        linked.setCreatedAt(java.time.LocalDateTime.now());
        OrderTable primary = row(first.getId(), true);
        primary.setCreatedAt(java.time.LocalDateTime.now().plusSeconds(5));
        when(orderTableRepository.findByOrderIdInAndReleasedAtIsNull(List.of(order.getId())))
                .thenReturn(List.of(linked, primary));
        when(tableRepository.findAllById(any())).thenReturn(List.of(first, second));

        var result = service.linkedTablesByOrderId(List.of(order.getId()));

        assertThat(result.get(order.getId()))
                .extracting(com.restaurant.pos.order.dto.LinkedTableDto::getTableNumber)
                .containsExactly(first.getTableNumber(), second.getTableNumber());
        assertThat(result.get(order.getId()).get(0).isPrimary()).isTrue();
        verify(orderTableRepository, never()).findByOrderIdAndReleasedAtIsNull(any());
    }

    @Test
    void invoiceTableLabels_useTheTablesTheBillWasFor_evenAfterSettlementReleasedThem() {
        // Settled order: its links were all released together at settlement. A table unlinked
        // earlier (T9) is not part of the bill. Running order: its open links are used.
        // An order without links falls back to its table number; one with no table gets null.
        RestaurantTable t4 = table("AVAILABLE");
        RestaurantTable t5 = table("AVAILABLE");
        RestaurantTable t9 = table("AVAILABLE");
        RestaurantTable t6 = table("OCCUPIED");
        java.time.LocalDateTime created = java.time.LocalDateTime.now().minusHours(2);
        java.time.LocalDateTime settledAt = java.time.LocalDateTime.now().minusMinutes(5);

        Order settled = order;
        settled.setTableNumber(t4.getTableNumber());
        OrderTable settledPrimary = row(t4.getId(), true);
        settledPrimary.setCreatedAt(created);
        settledPrimary.setReleasedAt(settledAt);
        OrderTable unlinkedEarlier = row(t9.getId(), false);
        unlinkedEarlier.setCreatedAt(created.plusMinutes(1));
        unlinkedEarlier.setReleasedAt(settledAt.minusMinutes(30));
        OrderTable settledJoined = row(t5.getId(), false);
        settledJoined.setCreatedAt(created.plusMinutes(2));
        settledJoined.setReleasedAt(settledAt);

        Order running = new Order();
        running.setId(UUID.randomUUID());
        running.setTableNumber(t6.getTableNumber());
        OrderTable runningPrimary = OrderTable.builder().id(UUID.randomUUID()).orderId(running.getId())
                .tableId(t6.getId()).primary(true).build();

        Order legacy = new Order();
        legacy.setId(UUID.randomUUID());
        legacy.setTableNumber("T-OLD");
        Order takeaway = new Order();
        takeaway.setId(UUID.randomUUID());

        when(orderTableRepository.findByOrderIdIn(any())).thenReturn(
                List.of(settledJoined, unlinkedEarlier, runningPrimary, settledPrimary));
        when(tableRepository.findAllById(any())).thenReturn(List.of(t4, t5, t9, t6));

        java.util.Map<UUID, String> labels = service.invoiceTableLabels(List.of(settled, running, legacy, takeaway));

        assertThat(labels.get(settled.getId())).isEqualTo(t4.getTableNumber() + " + " + t5.getTableNumber());
        assertThat(labels.get(running.getId())).isEqualTo(t6.getTableNumber());
        assertThat(labels.get(legacy.getId())).isEqualTo("T-OLD");
        assertThat(labels.get(takeaway.getId())).isNull();
        assertThat(service.invoiceTableLabels(List.of())).isEmpty();
        assertThat(service.invoiceTableLabels(null)).isEmpty();
    }

    @Test
    void transferTables_linksASourceTableThatHadNoRow_andRegistersAMissingTargetPrimary() {
        // QR dine-in and table-number-only orders set table_id without an order_tables row. Without a
        // row the kept source table would be freed by the next table reconcile (MERGED does not count).
        Order target = new Order();
        target.setId(UUID.randomUUID());
        target.setOrgId(orgId);
        target.setTableId(UUID.randomUUID());
        target.setTableNumber("T4");
        order.setTableId(UUID.randomUUID());
        order.setTableNumber("T5");
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId())).thenReturn(List.of());
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(target.getId())).thenReturn(List.of());

        service.transferTables(order, target);

        ArgumentCaptor<OrderTable> rows = ArgumentCaptor.forClass(OrderTable.class);
        verify(orderTableRepository, org.mockito.Mockito.times(2)).saveAndFlush(rows.capture());
        assertThat(rows.getAllValues()).allSatisfy(r -> {
            assertThat(r.getOrderId()).isEqualTo(target.getId());
            assertThat(r.getReleasedAt()).isNull();
        });
        assertThat(rows.getAllValues()).anySatisfy(r -> {
            assertThat(r.getTableId()).isEqualTo(target.getTableId());
            assertThat(r.isPrimary()).isTrue();
        });
        assertThat(rows.getAllValues()).anySatisfy(r -> {
            assertThat(r.getTableId()).isEqualTo(order.getTableId());
            assertThat(r.isPrimary()).isFalse();
        });
    }

    @Test
    void transferTables_doesNotDuplicateRowsThatAlreadyExist() {
        Order target = new Order();
        target.setId(UUID.randomUUID());
        target.setOrgId(orgId);
        target.setTableId(UUID.randomUUID());
        order.setTableId(UUID.randomUUID());
        OrderTable targetPrimary = OrderTable.builder().id(UUID.randomUUID()).orderId(target.getId())
                .tableId(target.getTableId()).primary(true).build();
        OrderTable sourcePrimary = row(order.getTableId(), true);
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(order.getId())).thenReturn(List.of(sourcePrimary));
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(target.getId())).thenReturn(List.of(targetPrimary));

        service.transferTables(order, target);

        assertThat(sourcePrimary.getOrderId()).isEqualTo(target.getId());
        verify(orderTableRepository, never()).saveAndFlush(any());
    }

    @Test
    void transferTables_sourceTableClaimedByAnotherOrder_isABusinessError() {
        Order target = new Order();
        target.setId(UUID.randomUUID());
        target.setOrgId(orgId);
        order.setTableId(UUID.randomUUID());
        order.setTableNumber("T5");
        when(orderTableRepository.findByOrderIdAndReleasedAtIsNull(any())).thenReturn(List.of());
        when(orderTableRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("uq open claim"));

        assertThatThrownBy(() -> service.transferTables(order, target))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("T5");
    }
}
