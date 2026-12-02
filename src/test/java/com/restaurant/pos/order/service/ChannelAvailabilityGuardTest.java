package com.restaurant.pos.order.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.domain.ProductChannel;
import com.restaurant.pos.product.repository.ProductRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChannelAvailabilityGuardTest {

    private ProductRepository productRepository;
    private ChannelAvailabilityGuard guard;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        productRepository = mock(ProductRepository.class);
        guard = new ChannelAvailabilityGuard(productRepository);
        tenantId = UUID.randomUUID();
        TenantContext.setCurrentTenant(tenantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Product product(String name, Set<ProductChannel> hidden) {
        Product p = new Product();
        p.setId(UUID.randomUUID());
        p.setName(name);
        p.setClientId(tenantId);
        p.setHiddenChannelSet(hidden);
        return p;
    }

    private OrderLine line(UUID productId, String name) {
        OrderLine l = new OrderLine();
        l.setProductId(productId);
        l.setProductName(name);
        return l;
    }

    private void stubProducts(Product... products) {
        when(productRepository.findByIdIn(anyList())).thenReturn(List.of(products));
    }

    @Test
    void productHiddenOnTableIsRejectedForTableAndAllowedForTakeaway() {
        Product burger = product("Burger", Set.of(ProductChannel.TABLE));
        stubProducts(burger);
        List<OrderLine> lines = List.of(line(burger.getId(), "Burger"));

        assertThatThrownBy(() -> guard.assertLinesAllowed(lines, ProductChannel.TABLE))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Item not available for TABLE: Burger");
        assertThatCode(() -> guard.assertLinesAllowed(lines, ProductChannel.TAKEAWAY))
                .doesNotThrowAnyException();
    }

    @Test
    void takeawayOrderAcceptsProductHiddenOnEveryOtherChannel() {
        Product burger = product("Burger", Set.of(ProductChannel.DELIVERY, ProductChannel.QR_SCAN, ProductChannel.TABLE));
        stubProducts(burger);
        List<OrderLine> lines = List.of(line(burger.getId(), "Burger"));

        assertThatCode(() -> guard.assertLinesAllowed(lines, ProductChannel.TAKEAWAY))
                .doesNotThrowAnyException();
    }

    @Test
    void ingredientIsRejectedOnEveryChannel() {
        Product flour = product("Flour", Set.of());
        flour.setIngredient(true);
        stubProducts(flour);
        List<OrderLine> lines = List.of(line(flour.getId(), "Flour"));

        for (ProductChannel channel : ProductChannel.values()) {
            assertThatThrownBy(() -> guard.assertLinesAllowed(lines, channel))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("Item not available for " + channel + ": Flour");
        }
    }

    @Test
    void lineWithNullProductIdIsIgnored() {
        List<OrderLine> lines = List.of(line(null, "Open item"));

        assertThatCode(() -> guard.assertLinesAllowed(lines, ProductChannel.TABLE))
                .doesNotThrowAnyException();
        verify(productRepository, never()).findByIdIn(anyList());
    }

    @Test
    void unknownOrOtherTenantProductIsSkipped() {
        Product foreign = product("Foreign", Set.of(ProductChannel.TABLE));
        foreign.setClientId(UUID.randomUUID());
        stubProducts(foreign);
        List<OrderLine> lines = List.of(line(foreign.getId(), "Foreign"), line(UUID.randomUUID(), "Missing"));

        assertThatCode(() -> guard.assertLinesAllowed(lines, ProductChannel.TABLE))
                .doesNotThrowAnyException();
    }

    @Test
    void emptyOrNullLinesAreANoOp() {
        assertThatCode(() -> guard.assertLinesAllowed(List.of(), ProductChannel.TABLE)).doesNotThrowAnyException();
        assertThatCode(() -> guard.assertLinesAllowed(null, ProductChannel.TABLE)).doesNotThrowAnyException();
        verify(productRepository, never()).findByIdIn(anyList());
    }

    // ─── Channel resolution (server-side, never client-sent) ─────────────

    @Test
    void posChannelFollowsFulfillmentType() {
        assertThat(ChannelAvailabilityGuard.resolvePosChannel("DINE_IN", "T4")).isEqualTo(ProductChannel.TABLE);
        assertThat(ChannelAvailabilityGuard.resolvePosChannel("TAKEAWAY", null)).isEqualTo(ProductChannel.TAKEAWAY);
        assertThat(ChannelAvailabilityGuard.resolvePosChannel("DELIVERY", null)).isEqualTo(ProductChannel.DELIVERY);
    }

    @Test
    void counterSaleResolvesToTakeaway() {
        // What the counter-sale screen posts today: fulfillmentType TAKEAWAY, tableNumber null
        assertThat(ChannelAvailabilityGuard.resolvePosChannel("TAKEAWAY", null)).isEqualTo(ProductChannel.TAKEAWAY);
        // Defensive: a COUNTER pseudo-table is takeaway even if tagged DINE_IN or left blank
        assertThat(ChannelAvailabilityGuard.resolvePosChannel("DINE_IN", "COUNTER")).isEqualTo(ProductChannel.TAKEAWAY);
        assertThat(ChannelAvailabilityGuard.resolvePosChannel(null, "counter")).isEqualTo(ProductChannel.TAKEAWAY);
        // A delivery raised from the counter stays DELIVERY
        assertThat(ChannelAvailabilityGuard.resolvePosChannel("DELIVERY", "COUNTER")).isEqualTo(ProductChannel.DELIVERY);
    }

    // ─── New-order and update helpers ────────────────────────────────────

    private Order saleOrder(String fulfillmentType, String tableNumber, OrderLine... lines) {
        Order o = new Order();
        o.setOrderType(OrderType.SALE);
        o.setFulfillmentType(fulfillmentType);
        o.setTableNumber(tableNumber);
        o.setLines(new ArrayList<>(List.of(lines)));
        return o;
    }

    @Test
    void newDineInSaleWithTableHiddenProductIsRejected() {
        Product burger = product("Burger", Set.of(ProductChannel.TABLE));
        stubProducts(burger);

        assertThatThrownBy(() -> guard.assertNewOrderAllowed(
                saleOrder("DINE_IN", "T1", line(burger.getId(), "Burger")), null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Item not available for TABLE: Burger");
    }

    @Test
    void newOfflineReplayIsNeverRejected() {
        Product burger = product("Burger", Set.of(ProductChannel.TABLE));
        stubProducts(burger);
        Order order = saleOrder("DINE_IN", "T1", line(burger.getId(), "Burger"));

        order.setSyncOrigin("MAIN_OFFLINE");
        assertThatCode(() -> guard.assertNewOrderAllowed(order, null)).doesNotThrowAnyException();

        order.setSyncOrigin(null);
        assertThatCode(() -> guard.assertNewOrderAllowed(order, "OFFLINE")).doesNotThrowAnyException();
    }

    @Test
    void offlineReplayWithHiddenLineLogsOneWarningAndStillPasses() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(ChannelAvailabilityGuard.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Product burger = product("Burger", Set.of(ProductChannel.TABLE));
            Product fries = product("Fries", Set.of(ProductChannel.TABLE));
            Product cola = product("Cola", Set.of());
            stubProducts(burger, fries, cola);
            Order order = saleOrder("DINE_IN", "T1", line(burger.getId(), "Burger"),
                    line(fries.getId(), "Fries"), line(cola.getId(), "Cola"));
            order.setSyncOrigin("MAIN_OFFLINE");
            order.setSourceLocalRef("LOCAL-42");

            assertThatCode(() -> guard.assertNewOrderAllowed(order, null)).doesNotThrowAnyException();

            List<ch.qos.logback.classic.spi.ILoggingEvent> warnings = appender.list.stream()
                    .filter(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN).toList();
            assertThat(warnings).hasSize(1);
            String msg = warnings.get(0).getFormattedMessage();
            assertThat(msg).contains("LOCAL-42").contains("TABLE").contains("Burger").contains("Fries")
                    .doesNotContain("Cola");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void offlineReplayWithoutHiddenLinesLogsNothing() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(ChannelAvailabilityGuard.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Product cola = product("Cola", Set.of());
            stubProducts(cola);
            Order order = saleOrder("DINE_IN", "T1", line(cola.getId(), "Cola"));

            assertThatCode(() -> guard.assertNewOrderAllowed(order, "OFFLINE")).doesNotThrowAnyException();
            assertThat(appender.list).noneMatch(e -> e.getLevel() == ch.qos.logback.classic.Level.WARN);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void offlineReplayLookupFailureNeverBlocksTheOrder() {
        when(productRepository.findByIdIn(anyList())).thenThrow(new RuntimeException("db down"));
        Order order = saleOrder("DINE_IN", "T1", line(UUID.randomUUID(), "Burger"));
        order.setSyncOrigin("MAIN_OFFLINE");

        assertThatCode(() -> guard.assertNewOrderAllowed(order, null)).doesNotThrowAnyException();
    }

    @Test
    void purchaseOrderWithIngredientIsNotChecked() {
        Product flour = product("Flour", Set.of());
        flour.setIngredient(true);
        stubProducts(flour);
        Order purchase = saleOrder("DINE_IN", null, line(flour.getId(), "Flour"));
        purchase.setOrderType(OrderType.PURCHASE);

        assertThatCode(() -> guard.assertNewOrderAllowed(purchase, null)).doesNotThrowAnyException();
        verify(productRepository, never()).findByIdIn(anyList());
    }

    @Test
    void updateChecksOnlyLinesNotAlreadyOnTheOrder() {
        Product hiddenOld = product("Old Soup", Set.of(ProductChannel.TABLE));
        Product hiddenNew = product("New Soup", Set.of(ProductChannel.TABLE));
        when(productRepository.findByIdIn(anyList())).thenAnswer(inv -> {
            List<UUID> ids = inv.getArgument(0);
            List<Product> out = new ArrayList<>();
            if (ids.contains(hiddenOld.getId())) out.add(hiddenOld);
            if (ids.contains(hiddenNew.getId())) out.add(hiddenNew);
            return out;
        });
        Order existing = saleOrder("DINE_IN", "T2", line(hiddenOld.getId(), "Old Soup"));

        Order keepLines = new Order();
        keepLines.setFulfillmentType(null);
        keepLines.setLines(new ArrayList<>(List.of(line(hiddenOld.getId(), "Old Soup"))));
        assertThatCode(() -> guard.assertUpdateAllowed(existing, keepLines)).doesNotThrowAnyException();

        Order addHidden = new Order();
        addHidden.setFulfillmentType(null);
        addHidden.setLines(new ArrayList<>(List.of(
                line(hiddenOld.getId(), "Old Soup"),
                line(hiddenNew.getId(), "New Soup"))));
        assertThatThrownBy(() -> guard.assertUpdateAllowed(existing, addHidden))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Item not available for TABLE: New Soup");
    }
}
