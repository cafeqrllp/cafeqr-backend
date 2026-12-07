package com.restaurant.pos.table.service;

import com.restaurant.pos.auth.service.EmailService;
import com.restaurant.pos.common.service.BranchContextService;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.OrderTable;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.order.repository.OrderTableRepository;
import com.restaurant.pos.table.domain.RestaurantTable;
import com.restaurant.pos.table.repository.RestaurantTableRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RestaurantTableServiceTest {

    private RestaurantTableRepository tableRepository;
    private com.restaurant.pos.order.repository.OrderRepository orderRepository;
    private EmailService emailService;
    private OrderTableRepository orderTableRepository;
    private RestaurantTableService tableService;
    private UUID clientId;
    private UUID branchId;

    @BeforeEach
    void setUp() {
        tableRepository = mock(RestaurantTableRepository.class);
        orderRepository = mock(com.restaurant.pos.order.repository.OrderRepository.class);
        emailService = mock(EmailService.class);
        orderTableRepository = mock(OrderTableRepository.class);
        tableService = new RestaurantTableService(tableRepository, orderRepository, orderTableRepository, emailService,
                new BranchContextService());
        clientId = UUID.randomUUID();
        branchId = UUID.randomUUID();
        TenantContext.setCurrentTenant(clientId);
        TenantContext.setCurrentOrg(branchId);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "owner@example.com",
                null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))
        ));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void superAdminSelectedBranchReadsOnlySelectedBranchTables() {
        when(tableRepository.findByClientIdAndOrgIdAndIsactiveOrderByDisplayOrderAscTableNumberAsc(clientId, branchId, "Y"))
                .thenReturn(List.of());

        tableService.getActiveTables();

        verify(tableRepository).findByClientIdAndOrgIdAndIsactiveOrderByDisplayOrderAscTableNumberAsc(clientId, branchId, "Y");
        verify(tableRepository, never()).findByClientIdAndIsactiveOrderByDisplayOrderAscTableNumberAsc(eq(clientId), any());
    }

    @Test
    void superAdminAllBranchesReadsAllTables() {
        TenantContext.setCurrentOrg(null);
        when(tableRepository.findByClientIdAndIsactiveOrderByDisplayOrderAscTableNumberAsc(clientId, "Y"))
                .thenReturn(List.of());

        tableService.getActiveTables();

        verify(tableRepository).findByClientIdAndIsactiveOrderByDisplayOrderAscTableNumberAsc(clientId, "Y");
    }

    @Test
    void allBranchesCreateUsesExplicitTargetBranch() {
        TenantContext.setCurrentOrg(null);
        UUID tableId = UUID.randomUUID();
        RestaurantTable input = RestaurantTable.builder()
                .tableNumber("T1")
                .orgId(branchId)
                .build();
        when(tableRepository.save(any(RestaurantTable.class))).thenAnswer(invocation -> {
            RestaurantTable table = invocation.getArgument(0);
            table.setId(tableId);
            return table;
        });
        when(tableRepository.findByIdAndClientId(tableId, clientId)).thenAnswer(invocation -> Optional.of(input));

        RestaurantTable saved = tableService.saveTable(input);

        assertThat(saved.getClientId()).isEqualTo(clientId);
        assertThat(saved.getOrgId()).isEqualTo(branchId);
        verify(tableRepository).save(input);
    }

    // ── Table status reconcile vs. joined tables (order_tables) ─────────

    private RestaurantTable occupiedTable(String number) {
        RestaurantTable table = RestaurantTable.builder()
                .tableNumber(number)
                .orgId(branchId)
                .status("OCCUPIED")
                .build();
        table.setId(UUID.randomUUID());
        return table;
    }

    private void stubTables(RestaurantTable... tables) {
        when(tableRepository.findByClientIdAndOrgIdAndIsactiveOrderByDisplayOrderAscTableNumberAsc(clientId, branchId, "Y"))
                .thenReturn(List.of(tables));
    }

    private void stubOpenLink(RestaurantTable table, UUID orderId) {
        when(orderTableRepository.findByTableIdAndReleasedAtIsNull(table.getId())).thenReturn(Optional.of(
                OrderTable.builder().orderId(orderId).tableId(table.getId()).primary(false).build()));
    }

    @Test
    void reconcile_keepsJoinedNonPrimaryTableOccupiedWhileItsOrderIsOpen() {
        // T5 is joined to an order whose primary table is T4: no order has table_id = T5.
        RestaurantTable t5 = occupiedTable("T5");
        UUID openOrderId = UUID.randomUUID();
        stubTables(t5);
        when(orderRepository.existsLiveOrderByTable(clientId, branchId, t5.getId(), "T5")).thenReturn(false);
        stubOpenLink(t5, openOrderId);
        when(orderRepository.existsLiveOrderById(clientId, openOrderId)).thenReturn(true);

        tableService.getActiveTables();

        assertThat(t5.getStatus()).isEqualTo("OCCUPIED");
        verify(tableRepository, never()).save(any(RestaurantTable.class));
    }

    @Test
    void reconcile_keepsMergedSourceTableOccupiedWhileLinkedToTheTarget() {
        // keepSourceTable=true: the MERGED source still has table_id = T2 (it does not count), and
        // the open order_tables row for T2 now belongs to the running target order.
        RestaurantTable t2 = occupiedTable("T2");
        UUID targetOrderId = UUID.randomUUID();
        stubTables(t2);
        when(orderRepository.existsLiveOrderByTable(clientId, branchId, t2.getId(), "T2")).thenReturn(false);
        stubOpenLink(t2, targetOrderId);
        when(orderRepository.existsLiveOrderById(clientId, targetOrderId)).thenReturn(true);

        tableService.getActiveTables();

        assertThat(t2.getStatus()).isEqualTo("OCCUPIED");
    }

    @Test
    void reconcile_freesMergedSourceTableThatWasNotKept() {
        // keepSourceTable=false: the source's rows were released and the MERGED order does not count.
        RestaurantTable t2 = occupiedTable("T2");
        stubTables(t2);
        when(orderRepository.existsLiveOrderByTable(clientId, branchId, t2.getId(), "T2")).thenReturn(false);
        when(orderTableRepository.findByTableIdAndReleasedAtIsNull(t2.getId())).thenReturn(Optional.empty());

        tableService.getActiveTables();

        assertThat(t2.getStatus()).isEqualTo("AVAILABLE");
        verify(tableRepository).save(t2);
    }

    @Test
    void reconcile_freesTableWhoseOpenLinkBelongsToAClosedOrder() {
        RestaurantTable t7 = occupiedTable("T7");
        UUID closedOrderId = UUID.randomUUID();
        stubTables(t7);
        when(orderRepository.existsLiveOrderByTable(clientId, branchId, t7.getId(), "T7")).thenReturn(false);
        stubOpenLink(t7, closedOrderId);
        when(orderRepository.existsLiveOrderById(clientId, closedOrderId)).thenReturn(false);

        tableService.getActiveTables();

        assertThat(t7.getStatus()).isEqualTo("AVAILABLE");
    }

    @Test
    void liveOrderQueries_doNotCountAMergedOrderAsOccupyingATable() throws Exception {
        // A table whose only order is MERGED (and has no open order_tables row) must be freed.
        String byTable = OrderRepository.class.getMethod("existsLiveOrderByTable",
                UUID.class, UUID.class, UUID.class, String.class).getAnnotation(Query.class).value();
        String byId = OrderRepository.class.getMethod("existsLiveOrderById", UUID.class, UUID.class)
                .getAnnotation(Query.class).value();
        assertThat(byTable).contains("'MERGED'", "'COMPLETED'", "'CANCELLED'", "'VOID'", "'PAID'");
        assertThat(byId).contains("'MERGED'", "'COMPLETED'", "'CANCELLED'", "'VOID'", "'PAID'");
    }
}
