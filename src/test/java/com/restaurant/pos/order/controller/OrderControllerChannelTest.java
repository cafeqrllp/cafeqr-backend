package com.restaurant.pos.order.controller;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.idempotency.IdempotencyGuard;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderLine;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.dto.CreateOrderRequest;
import com.restaurant.pos.order.dto.IdempotentCreateResult;
import com.restaurant.pos.order.dto.OrderDtoMapper;
import com.restaurant.pos.order.dto.OrderResponseDto;
import com.restaurant.pos.order.dto.UpdateOrderRequest;
import com.restaurant.pos.order.service.ChannelAvailabilityGuard;
import com.restaurant.pos.order.service.OrderRequestFingerprintService;
import com.restaurant.pos.order.service.OrderService;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderControllerChannelTest {

    private OrderService orderService;
    private OrderDtoMapper orderDtoMapper;
    private ProductRepository productRepository;
    private OrderController controller;
    private UUID tenantId;
    private Product oldSoup;
    private Product newSoup;

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        orderDtoMapper = mock(OrderDtoMapper.class);
        productRepository = mock(ProductRepository.class);
        OrderRequestFingerprintService fingerprintService = mock(OrderRequestFingerprintService.class);
        controller = new OrderController(orderService, orderDtoMapper, mock(IdempotencyGuard.class),
                fingerprintService, new ChannelAvailabilityGuard(productRepository),
                mock(com.restaurant.pos.order.service.OrderMergeService.class));

        tenantId = UUID.randomUUID();
        TenantContext.setCurrentTenant(tenantId);

        oldSoup = product("Old Soup");
        newSoup = product("New Soup");
        when(productRepository.findByIdIn(anyList())).thenAnswer(inv -> {
            List<UUID> ids = inv.getArgument(0);
            List<Product> out = new ArrayList<>();
            if (ids.contains(oldSoup.getId())) out.add(oldSoup);
            if (ids.contains(newSoup.getId())) out.add(newSoup);
            return out;
        });
        when(orderDtoMapper.toResponseDto(any())).thenReturn(OrderResponseDto.builder().build());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Product product(String name) {
        Product p = new Product();
        p.setId(UUID.randomUUID());
        p.setName(name);
        p.setClientId(tenantId);
        p.setHiddenChannelSet(Set.of(ProductChannel.TABLE));
        return p;
    }

    private OrderLine line(Product p) {
        OrderLine l = new OrderLine();
        l.setProductId(p.getId());
        l.setProductName(p.getName());
        return l;
    }

    private Order order(String fulfillmentType, String tableNumber, OrderLine... lines) {
        Order o = new Order();
        o.setOrderType(OrderType.SALE);
        o.setFulfillmentType(fulfillmentType);
        o.setTableNumber(tableNumber);
        o.setLines(new ArrayList<>(List.of(lines)));
        return o;
    }

    // ─── Create ──────────────────────────────────────────────────────────

    @Test
    void createDineInWithTableHiddenProductIsRejected() {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setOrderType(OrderType.SALE);
        when(orderDtoMapper.toEntity(any(CreateOrderRequest.class))).thenReturn(order("DINE_IN", "T1", line(newSoup)));

        assertThatThrownBy(() -> controller.createOrder(null, request))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Item not available for TABLE: New Soup");
        verify(orderService, never()).createOrderIdempotently(any());
    }

    @Test
    void createTakeawayWithTableHiddenProductSucceeds() {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setOrderType(OrderType.SALE);
        Order mapped = order("TAKEAWAY", null, line(newSoup));
        when(orderDtoMapper.toEntity(any(CreateOrderRequest.class))).thenReturn(mapped);
        when(orderService.createOrderIdempotently(mapped)).thenReturn(new IdempotentCreateResult(mapped, true));

        assertThat(controller.createOrder(null, request).getStatusCode().value()).isEqualTo(201);
    }

    // ─── Update ──────────────────────────────────────────────────────────

    @Test
    void updateWithoutNewLinesSucceedsEvenWhenExistingItemIsNowHidden() {
        UUID id = UUID.randomUUID();
        Order existing = order("DINE_IN", "T2", line(oldSoup));
        Order updates = order(null, null, line(oldSoup));
        updates.setOrderStatus("BILLED");
        when(orderService.getOrder(id)).thenReturn(existing);
        when(orderDtoMapper.toEntity(any(UpdateOrderRequest.class))).thenReturn(updates);
        when(orderService.updateOrder(eq(id), any())).thenReturn(existing);

        assertThat(controller.updateOrder(id, new UpdateOrderRequest()).getStatusCode().is2xxSuccessful()).isTrue();
        verify(orderService).updateOrder(id, updates);
    }

    @Test
    void updateWithNoLinesAtAllSkipsTheGuard() {
        UUID id = UUID.randomUUID();
        Order updates = new Order();
        updates.setLines(null);
        when(orderDtoMapper.toEntity(any(UpdateOrderRequest.class))).thenReturn(updates);
        when(orderService.updateOrder(eq(id), any())).thenReturn(new Order());

        assertThat(controller.updateOrder(id, new UpdateOrderRequest()).getStatusCode().is2xxSuccessful()).isTrue();
        verify(orderService, never()).getOrder(any());
    }

    @Test
    void updateAddingANewHiddenLineIsRejected() {
        UUID id = UUID.randomUUID();
        Order existing = order("DINE_IN", "T2", line(oldSoup));
        Order updates = order(null, null, line(oldSoup), line(newSoup));
        when(orderService.getOrder(id)).thenReturn(existing);
        when(orderDtoMapper.toEntity(any(UpdateOrderRequest.class))).thenReturn(updates);

        assertThatThrownBy(() -> controller.updateOrder(id, new UpdateOrderRequest()))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Item not available for TABLE: New Soup");
        verify(orderService, never()).updateOrder(any(), any());
    }
}
