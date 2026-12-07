package com.restaurant.pos.order.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.accounting.service.AccountingPostingService;
import com.restaurant.pos.client.repository.TerminalRepository;
import com.restaurant.pos.common.dto.ConfigurationDto;
import com.restaurant.pos.common.service.BranchContextService;
import com.restaurant.pos.common.service.CurrencyScaleService;
import com.restaurant.pos.common.service.SystemConfigurationService;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.credit.repository.CreditCustomerRepository;
import com.restaurant.pos.inventory.service.InventoryService;
import com.restaurant.pos.invoice.repository.InvoiceRepository;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.dto.report.SalesDashboardQuery;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.order.repository.PaymentRepository;
import com.restaurant.pos.order.repository.PaymentSplitRepository;
import com.restaurant.pos.pos.sale.query.PosSaleProjectionRepository;
import com.restaurant.pos.print.service.PrintJobService;
import com.restaurant.pos.product.repository.ProductRepository;
import com.restaurant.pos.purchasing.repository.CurrencyRepository;
import com.restaurant.pos.purchasing.repository.CustomerRepository;
import com.restaurant.pos.sequence.service.DocumentSequenceService;
import com.restaurant.pos.sequence.service.OfflineSequenceLeaseService;
import com.restaurant.pos.table.repository.RestaurantTableRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A merge leaves the source order with status MERGED and its old (stale) totals, while its active lines
 * now belong to the target. Every sales, stock, loyalty and live-order figure must ignore the MERGED
 * source, so the merged items are counted exactly once, on the target.
 */
class MergedOrderExclusionTest {

    private OrderRepository orderRepository;
    private InventoryService inventoryService;
    private ProductRepository productRepository;
    private OrderService orderService;
    private UUID clientId;
    private UUID orgId;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        inventoryService = mock(InventoryService.class);
        productRepository = mock(ProductRepository.class);
        SystemConfigurationService configurationService = mock(SystemConfigurationService.class);
        when(configurationService.getEffectiveConfigurationForBranch(any())).thenReturn(ConfigurationDto.builder()
                .taxEnabled(true).pricesIncludeTax(false).currencyDecimalPlaces(2).build());
        com.restaurant.pos.common.context.TimezoneResolver timezoneResolver =
                mock(com.restaurant.pos.common.context.TimezoneResolver.class);
        when(timezoneResolver.resolveTimezone(any(), any())).thenReturn(java.time.ZoneId.of("UTC"));

        orderService = new OrderService(
                orderRepository,
                mock(InvoiceRepository.class),
                mock(PaymentRepository.class),
                mock(PaymentSplitRepository.class),
                mock(com.restaurant.pos.accounting.repository.PaymentAllocationRepository.class),
                mock(AccountingPostingService.class),
                inventoryService,
                mock(com.restaurant.pos.inventory.repository.StockLedgerRepository.class),
                mock(RestaurantTableRepository.class),
                mock(DocumentSequenceService.class),
                mock(OfflineSequenceLeaseService.class),
                mock(PrintJobService.class),
                mock(com.restaurant.pos.print.service.PrintConfigurationService.class),
                productRepository,
                mock(CustomerRepository.class),
                mock(CreditCustomerRepository.class),
                configurationService,
                new ObjectMapper(),
                new BranchContextService(),
                mock(com.restaurant.pos.auth.repository.UserRepository.class),
                mock(com.restaurant.pos.push.service.PushNotificationService.class),
                timezoneResolver,
                mock(CurrencyRepository.class),
                new CurrencyScaleService(mock(CurrencyRepository.class)),
                new OrderCalculationService(),
                mock(com.restaurant.pos.loyalty.command.LoyaltyCommandService.class),
                mock(org.springframework.context.ApplicationContext.class),
                mock(org.springframework.context.ApplicationEventPublisher.class),
                mock(OrderTableService.class));

        clientId = UUID.randomUUID();
        orgId = UUID.randomUUID();
        TenantContext.setCurrentTenant(clientId);
        TenantContext.setCurrentOrg(orgId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Order mergedSourceWithLines() {
        Order source = Order.builder()
                .id(UUID.randomUUID())
                .orderType(OrderType.SALE)
                .orderStatus("MERGED")
                .paymentStatus("PENDING")
                .mergedIntoOrderId(UUID.randomUUID())
                .warehouseId(UUID.randomUUID())
                .grandTotal(new BigDecimal("250.00"))
                .isactive("Y")
                .lines(new ArrayList<>())
                .build();
        source.setClientId(clientId);
        source.setOrgId(orgId);
        OrderLine line = new OrderLine();
        line.setId(UUID.randomUUID());
        line.setProductId(UUID.randomUUID());
        line.setQuantity(new BigDecimal("2"));
        line.setLineTotal(new BigDecimal("250.00"));
        line.setIsactive("Y");
        line.setOrder(source);
        source.getLines().add(line);
        return source;
    }

    @Test
    void merged_orderIsNotCountedInSalesOrStockOrLoyalty() {
        Order source = mergedSourceWithLines();

        // Loyalty: a MERGED order earns nothing; its items earn on the target when it is settled.
        assertThat(orderService.computeLoyaltyEligibleAmount(source)).isEqualByComparingTo(BigDecimal.ZERO);

        // Stock: deduction is a no-op for a MERGED order (its items are deducted with the target).
        ReflectionTestUtils.invokeMethod(orderService, "deductStockForSale", source);
        verifyNoInteractions(inventoryService);
        verifyNoInteractions(productRepository);
        assertThat(source.getIsStockDeducted()).isNotEqualTo(Boolean.TRUE);

        // Sales: the POS live-order list never shows the MERGED source as a running order.
        when(orderRepository.findLiveOrders(eq(clientId), eq(orgId), eq(OrderType.SALE), any()))
                .thenReturn(List.of());
        orderService.getLiveSalesOrders();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<String>> closed = ArgumentCaptor.forClass(Collection.class);
        verify(orderRepository).findLiveOrders(eq(clientId), eq(orgId), eq(OrderType.SALE), closed.capture());
        assertThat(closed.getValue()).contains("MERGED", "CANCELLED", "VOID", "COMPLETED", "PAID");
    }

    @Test
    void nonMergedOrder_stillEarnsLoyalty() {
        Order order = mergedSourceWithLines();
        order.setOrderStatus("COMPLETED");
        order.setMergedIntoOrderId(null);
        assertThat(orderService.computeLoyaltyEligibleAmount(order)).isEqualByComparingTo("250.00");
    }

    // ── Sales dashboard (SalesQueryService) ─────────────────────────────

    private List<String> dashboardSql(String status) {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesQueryService service = new SalesQueryService(jdbc, mock(TerminalRepository.class),
                mock(BranchContextService.class), mock(CurrencyScaleService.class));
        SalesDashboardQuery query = SalesDashboardQuery.builder()
                .from(Instant.now().minus(1, ChronoUnit.DAYS))
                .to(Instant.now())
                .status(status)
                .build();
        service.getDashboard(query);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).queryForObject(sql.capture(), any(SqlParameterSource.class), any(RowMapper.class));
        return sql.getAllValues();
    }

    @Test
    void salesSummary_neverSumsTheStaleTotalsOfAMergedSource() {
        // Default (all statuses) view: the summary that sums total_amount / grand_total and counts
        // items sold must leave MERGED orders out. The target's lines are counted once, on the target.
        String summarySql = dashboardSql(null).stream()
                .filter(s -> s.contains("SUM(fo.grand_total)"))
                .findFirst().orElseThrow();
        String filteredOrders = summarySql.substring(0, summarySql.indexOf(") SELECT"));
        assertThat(filteredOrders).contains("o.order_status <> 'MERGED'");
    }

    @Test
    void salesSummary_liveFilterExcludesMergedOrders() {
        String summarySql = dashboardSql("LIVE").stream()
                .filter(s -> s.contains("SUM(fo.grand_total)"))
                .findFirst().orElseThrow();
        String liveClause = summarySql.substring(summarySql.indexOf("o.order_status NOT IN"));
        liveClause = liveClause.substring(0, liveClause.indexOf(')') + 1);
        assertThat(liveClause).contains("'MERGED'");
    }

    // ── Business overview + daily rollup (shared filter) ────────────────

    @Test
    void overviewAndRollup_excludeMergedOrders() {
        assertThat(OrderOverviewService.ACTIVE_FILTER).contains("'MERGED'").contains("'VOID'");
    }

    // ── POS live-order projections ─────────────────────────────────────

    private static String queryOf(Class<?> repo, String methodName) {
        Method method = Arrays.stream(repo.getMethods())
                .filter(m -> m.getName().equals(methodName))
                .findFirst().orElseThrow();
        return method.getAnnotation(Query.class).value();
    }

    @Test
    void posLiveOrderQueries_hideMergedAndTellClientsToDropIt() {
        assertThat(queryOf(PosSaleProjectionRepository.class, "findLiveSalesOrders"))
                .contains("o.order_status <> 'MERGED'");
        assertThat(queryOf(PosSaleProjectionRepository.class, "findLiveSalesOrdersUpdatedAfter"))
                .contains("o.order_status <> 'MERGED'");
        // The incremental feed reports orders that left the live list; a merged source must be one.
        String removed = queryOf(PosSaleProjectionRepository.class, "findRemovedLiveOrderIdsSince");
        // Two index-friendly arms instead of an OR: the terminal arm keeps the exact IN list of the
        // idx_orders_pos_live_terminal_sync partial index; the MERGED arm implies the NOT IN predicate
        // of idx_orders_pos_live_incremental. Each arm keeps the cursor, ORDER BY and LIMIT 200, and
        // the union is ordered and limited again.
        String[] arms = removed.split("UNION ALL");
        assertThat(arms).hasSize(2);
        assertThat(arms[0]).contains("o.order_status IN ('COMPLETED', 'CANCELLED', 'VOID')")
                .doesNotContain("MERGED")
                .contains("CAST(:cursorTime AS timestamp)", "ORDER BY o.updated_at ASC, o.id ASC", "LIMIT 200");
        assertThat(arms[1]).contains("o.order_status = 'MERGED'")
                .contains("CAST(:cursorTime AS timestamp)", "ORDER BY o.updated_at ASC, o.id ASC", "LIMIT 200");
        String outer = arms[1].substring(arms[1].lastIndexOf(')'));
        assertThat(outer).contains("ORDER BY", "LIMIT 200");
        assertThat(removed).doesNotContain(" OR o.order_status = 'MERGED'");
    }

    // ── Platform GMV (founder dashboard) ────────────────────────────────

    @Test
    void platformGmv_excludesMergedOrders() {
        assertThat(queryOf(OrderRepository.class, "sumPlatformGmv")).contains("'MERGED'");
        assertThat(queryOf(OrderRepository.class, "aggregateClientOrderStats")).contains("'MERGED'");
        assertThat(queryOf(OrderRepository.class, "countAllSaleOrders")).contains("'MERGED'");
    }
}
