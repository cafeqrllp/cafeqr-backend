package com.restaurant.pos.order.controller;

import com.restaurant.pos.client.repository.TerminalRepository;
import com.restaurant.pos.common.context.TimezoneResolver;
import com.restaurant.pos.common.dto.ApiResponse;
import com.restaurant.pos.common.idempotency.IdempotencyGuard;
import com.restaurant.pos.common.service.CurrencyScaleService;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.dto.LinkedTableDto;
import com.restaurant.pos.order.dto.OrderAddTableRequest;
import com.restaurant.pos.order.dto.OrderDtoMapper;
import com.restaurant.pos.order.dto.OrderMergeRequest;
import com.restaurant.pos.order.dto.OrderResponseDto;
import com.restaurant.pos.order.repository.PaymentRepository;
import com.restaurant.pos.order.repository.PaymentSplitRepository;
import com.restaurant.pos.order.service.ChannelAvailabilityGuard;
import com.restaurant.pos.order.service.OrderRequestFingerprintService;
import com.restaurant.pos.order.service.OrderMergeService;
import com.restaurant.pos.order.service.OrderService;
import com.restaurant.pos.auth.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderControllerTableLinkTest {

    private OrderService orderService;
    private OrderMergeService orderMergeService;
    private OrderDtoMapper mapper;
    private OrderController controller;

    @BeforeEach
    void setUp() {
        TenantContext.setCurrentTenant(UUID.randomUUID());
        orderService = mock(OrderService.class);
        orderMergeService = mock(OrderMergeService.class);
        TimezoneResolver timezoneResolver = mock(TimezoneResolver.class);
        when(timezoneResolver.resolveTimezone(any(), any())).thenReturn(ZoneId.of("UTC"));
        mapper = new OrderDtoMapper(mock(UserRepository.class), timezoneResolver, mock(PaymentRepository.class),
                mock(PaymentSplitRepository.class), mock(TerminalRepository.class), mock(CurrencyScaleService.class));
        controller = new OrderController(orderService, mapper, mock(IdempotencyGuard.class),
                mock(OrderRequestFingerprintService.class), mock(ChannelAvailabilityGuard.class), orderMergeService);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Order orderOn(String primaryNumber, LinkedTableDto... tables) {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderType(OrderType.SALE);
        order.setTableId(UUID.randomUUID());
        order.setTableNumber(primaryNumber);
        order.setLinkedTables(List.of(tables));
        return order;
    }

    private LinkedTableDto table(String number, boolean primary) {
        return LinkedTableDto.builder().id(UUID.randomUUID()).tableNumber(number).primary(primary).build();
    }

    @Test
    void mapper_buildsTableLabelWithLinkedTables() {
        OrderResponseDto dto = mapper.toResponseDto(orderOn("T4", table("T4", true), table("T5", false), table("T6", false)));

        assertThat(dto.getTableNumber()).isEqualTo("T4");
        assertThat(dto.getTableLabel()).isEqualTo("T4 + T5 + T6");
        assertThat(dto.getLinkedTables()).extracting(LinkedTableDto::getTableNumber).containsExactly("T4", "T5", "T6");
        assertThat(dto.getLinkedTables().get(0).isPrimary()).isTrue();
    }

    @Test
    void mapper_labelEqualsTableNumberWhenOnlyOneTable() {
        assertThat(mapper.toResponseDto(orderOn("T4", table("T4", true))).getTableLabel()).isEqualTo("T4");
        // Orders created before order_tables existed have no link rows at all.
        assertThat(mapper.toResponseDto(orderOn("T4")).getTableLabel()).isEqualTo("T4");
        assertThat(mapper.toResponseDto(new Order()).getTableLabel()).isNull();
    }

    @Test
    void addTable_returnsOkWithBothTablesLinked() {
        Order order = orderOn("T4", table("T4", true), table("T5", false));
        UUID tableId = UUID.randomUUID();
        OrderAddTableRequest request = new OrderAddTableRequest();
        request.setTableId(tableId);
        when(orderService.addTable(eq(order.getId()), any(OrderAddTableRequest.class))).thenReturn(order);

        ResponseEntity<ApiResponse<OrderResponseDto>> response = controller.addTable(order.getId(), request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().getData().getLinkedTables()).hasSize(2);
        assertThat(response.getBody().getData().getTableLabel()).isEqualTo("T4 + T5");
        verify(orderService).addTable(order.getId(), request);
    }

    @Test
    void removeTable_returnsOkAndDelegates() {
        Order order = orderOn("T4", table("T4", true));
        UUID tableId = UUID.randomUUID();
        when(orderService.removeTable(order.getId(), tableId)).thenReturn(order);

        ResponseEntity<ApiResponse<OrderResponseDto>> response = controller.removeTable(order.getId(), tableId);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().getData().getLinkedTables()).hasSize(1);
        verify(orderService).removeTable(order.getId(), tableId);
    }

    @Test
    void merge_returnsMergedTargetWithWarnings() {
        Order target = orderOn("T4", table("T4", true), table("T5", false));
        OrderMergeRequest request = new OrderMergeRequest();
        request.setSourceOrderId(UUID.randomUUID());
        request.setKeepSourceTable(true);
        when(orderMergeService.merge(target.getId(), request)).thenReturn(
                new OrderMergeService.MergeResult(target, List.of("Order-level discount was not carried over")));

        ResponseEntity<ApiResponse<OrderResponseDto>> response = controller.mergeOrder(target.getId(), request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().getData().getId()).isEqualTo(target.getId());
        assertThat(response.getBody().getData().getTableLabel()).isEqualTo("T4 + T5");
        assertThat(response.getBody().getWarnings()).containsExactly("Order-level discount was not carried over");
        verify(orderMergeService).merge(target.getId(), request);
    }
}
