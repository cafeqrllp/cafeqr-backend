package com.restaurant.pos.order.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurant.pos.accounting.service.AccountingPostingService;
import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.dto.ConfigurationDto;
import com.restaurant.pos.common.service.SystemConfigurationService;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.credit.domain.CreditCustomer;
import com.restaurant.pos.credit.repository.CreditCustomerRepository;
import com.restaurant.pos.inventory.service.InventoryService;
import com.restaurant.pos.invoice.repository.InvoiceRepository;
import com.restaurant.pos.invoice.domain.Invoice;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.domain.OrderType;
import com.restaurant.pos.order.domain.Payment;
import com.restaurant.pos.order.domain.PaymentType;
import com.restaurant.pos.order.dto.CreateOrderRequest;
import com.restaurant.pos.order.dto.OrderCancelRequest;
import com.restaurant.pos.order.dto.OrderMoveTableRequest;
import com.restaurant.pos.order.dto.OrderSettleRequest;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.order.repository.PaymentRepository;
import com.restaurant.pos.order.repository.PaymentSplitRepository;
import com.restaurant.pos.print.service.PrintJobService;
import com.restaurant.pos.product.repository.ProductRepository;
import com.restaurant.pos.purchasing.domain.Customer;
import com.restaurant.pos.purchasing.repository.CustomerRepository;
import com.restaurant.pos.purchasing.repository.CurrencyRepository;
import com.restaurant.pos.sequence.domain.DocumentType;
import com.restaurant.pos.sequence.service.DocumentSequenceService;
import com.restaurant.pos.sequence.service.OfflineSequenceLeaseService;
import com.restaurant.pos.table.repository.RestaurantTableRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceTest {

        private OrderRepository orderRepository;
        private InvoiceRepository invoiceRepository;
        private PaymentRepository paymentRepository;
        private AccountingPostingService accountingPostingService;
        private DocumentSequenceService sequenceService;
        private CustomerRepository customerRepository;
        private CreditCustomerRepository creditCustomerRepository;
        private SystemConfigurationService configurationService;
        private OrderService orderService;
        private RestaurantTableRepository tableRepository;
        private OrderTableService orderTableService;
        private com.restaurant.pos.loyalty.command.LoyaltyCommandService loyaltyCommandService;

        private UUID clientId;
        private UUID orgId;

        @BeforeEach
        void setUp() {
                orderRepository = mock(OrderRepository.class);
                tableRepository = mock(RestaurantTableRepository.class);
                orderTableService = mock(OrderTableService.class);
                loyaltyCommandService = mock(com.restaurant.pos.loyalty.command.LoyaltyCommandService.class);
                invoiceRepository = mock(InvoiceRepository.class);
                paymentRepository = mock(PaymentRepository.class);
                sequenceService = mock(DocumentSequenceService.class);
                customerRepository = mock(CustomerRepository.class);
                creditCustomerRepository = mock(CreditCustomerRepository.class);
                configurationService = mock(SystemConfigurationService.class);
                ConfigurationDto mockConfig = ConfigurationDto.builder()
                                .taxEnabled(true)
                                .pricesIncludeTax(false)
                                .currencyDecimalPlaces(2)
                                .build();
                when(configurationService.getEffectiveConfigurationForBranch(any())).thenReturn(mockConfig);

                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> {
                        Invoice inv = invocation.getArgument(0);
                        if (inv.getInvoiceNo() == null) {
                                inv.setInvoiceNo("INV-MOCK");
                        }
                        return inv;
                });
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

                accountingPostingService = mock(AccountingPostingService.class);

                com.restaurant.pos.common.context.TimezoneResolver timezoneResolver = mock(
                                com.restaurant.pos.common.context.TimezoneResolver.class);
                when(timezoneResolver.resolveTimezone(any(), any())).thenReturn(java.time.ZoneId.of("UTC"));

                orderService = new OrderService(
                                orderRepository,
                                invoiceRepository,
                                paymentRepository,
                                mock(PaymentSplitRepository.class),
                                mock(com.restaurant.pos.accounting.repository.PaymentAllocationRepository.class),
                                accountingPostingService,
                                mock(InventoryService.class),
                                mock(com.restaurant.pos.inventory.repository.StockLedgerRepository.class),
                                tableRepository,
                                sequenceService,
                                mock(OfflineSequenceLeaseService.class),
                                mock(PrintJobService.class),
                                mock(com.restaurant.pos.print.service.PrintConfigurationService.class),
                                mock(ProductRepository.class),
                                customerRepository,
                                creditCustomerRepository,
                                configurationService,
                                new ObjectMapper(),
                                new com.restaurant.pos.common.service.BranchContextService(),
                                mock(com.restaurant.pos.auth.repository.UserRepository.class),
                                mock(com.restaurant.pos.push.service.PushNotificationService.class),
                                timezoneResolver,
                                mock(CurrencyRepository.class),
                                new com.restaurant.pos.common.service.CurrencyScaleService(mock(CurrencyRepository.class)),
                                new OrderCalculationService(),
                                loyaltyCommandService,
                                mock(org.springframework.context.ApplicationContext.class),
                                mock(org.springframework.context.ApplicationEventPublisher.class),
                                orderTableService);

                clientId = UUID.randomUUID();
                orgId = UUID.randomUUID();
                TenantContext.setCurrentTenant(clientId);
                TenantContext.setCurrentOrg(orgId);
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                                "staff@example.com",
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        }

        @AfterEach
        void tearDown() {
                TenantContext.clear();
                SecurityContextHolder.clearContext();
        }

        @Test
        void superAdminSelectedBranchScopesLiveSalesOrders() {
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                                "owner@example.com",
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
                when(orderRepository.findLiveOrders(eq(clientId), eq(orgId), eq(OrderType.SALE), any()))
                                .thenReturn(List.of());

                orderService.getLiveSalesOrders();

                verify(orderRepository).findLiveOrders(eq(clientId), eq(orgId), eq(OrderType.SALE), any());
        }

        @Test
        void superAdminAllBranchesLeavesLiveSalesOrdersUnscoped() {
                TenantContext.setCurrentOrg(null);
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                                "owner@example.com",
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
                when(orderRepository.findLiveOrders(eq(clientId), isNull(), eq(OrderType.SALE), any()))
                                .thenReturn(List.of());

                orderService.getLiveSalesOrders();

                verify(orderRepository).findLiveOrders(eq(clientId), isNull(), eq(OrderType.SALE), any());
        }

        @Test
        void superAdminSelectedBranchScopesSalesHistorySearches() {
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                                "owner@example.com",
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
                when(orderRepository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());
                when(customerRepository.findIdsByClientAndOrgAndSearch(eq(clientId), eq(orgId), eq("%inv-1%")))
                                .thenReturn(List.of());
                when(customerRepository.findLinkedOrderIdsByClientAndOrgAndCustomerSearch(eq(clientId), eq(orgId),
                                eq("%inv-1%")))
                                .thenReturn(List.of());

                orderService.getSalesOrderHistory(
                                Instant.parse("2026-05-23T00:00:00Z"),
                                Instant.parse("2026-05-23T23:59:59Z"),
                                0,
                                20,
                                "INV-1");

                verify(customerRepository).findIdsByClientAndOrgAndSearch(eq(clientId), eq(orgId), eq("%inv-1%"));
                verify(customerRepository).findLinkedOrderIdsByClientAndOrgAndCustomerSearch(eq(clientId), eq(orgId),
                                eq("%inv-1%"));
                capturedSalesHistorySpecs(2).forEach(spec -> assertSpecificationFiltersOrg(spec, orgId));
        }

        @Test
        void superAdminWithAllBranchesSelectionReadsSalesHistoryAcrossBranches() {
                TenantContext.setCurrentOrg(null);
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                                "owner@example.com",
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));
                when(orderRepository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

                orderService.getSalesOrderHistory(
                                Instant.parse("2026-05-23T00:00:00Z"),
                                Instant.parse("2026-05-23T23:59:59Z"),
                                0,
                                20,
                                null);

                // "All branches" = no org filter (still limited to the super admin's own client).
                capturedSalesHistorySpecs(1).forEach(this::assertSpecificationDoesNotFilterOrg);
        }

        @Test
        void superAdminWithAllBranchesSelectionCannotNarrowToAnotherBranchByParameter() {
                TenantContext.setCurrentOrg(null);
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                                "owner@example.com",
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))));

                assertThatThrownBy(() -> orderService.getSalesOrderHistory(
                                Instant.parse("2026-05-23T00:00:00Z"),
                                Instant.parse("2026-05-23T23:59:59Z"),
                                0,
                                20,
                                null,
                                null,
                                UUID.randomUUID(),
                                null))
                                .isInstanceOf(BusinessException.class)
                                .hasMessageContaining("does not match the active branch");

                verify(orderRepository, never()).findAll(any(Specification.class), any(Pageable.class));
        }

        @Test
        void staffSalesHistoryUsesAssignedBranchScope() {
                when(orderRepository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

                orderService.getSalesOrderHistory(
                                Instant.parse("2026-05-23T00:00:00Z"),
                                Instant.parse("2026-05-23T23:59:59Z"),
                                0,
                                20,
                                null);

                capturedSalesHistorySpecs(1).forEach(spec -> assertSpecificationFiltersOrg(spec, orgId));
        }

        @Test
        void staffSalesHistoryIgnoresExplicitOrgParamAndUsesAssignedBranchScope() {
                when(orderRepository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());
                UUID explicitOtherOrgId = UUID.randomUUID();

                orderService.getSalesOrderHistory(
                                Instant.parse("2026-05-23T00:00:00Z"),
                                Instant.parse("2026-05-23T23:59:59Z"),
                                0,
                                20,
                                null,
                                null,
                                explicitOtherOrgId,
                                null);

                capturedSalesHistorySpecs(1).forEach(spec -> assertSpecificationFiltersOrg(spec, orgId));
        }

        @Test
        void createOrderStoresMultipleCustomerLinksOnCustomersTable() throws Exception {
                UUID orderId = UUID.randomUUID();
                UUID customerAId = UUID.randomUUID();
                UUID customerBId = UUID.randomUUID();

                Customer customerA = Customer.builder().id(customerAId).name("Rahul").phone("123456").build();
                customerA.setClientId(clientId);
                customerA.setOrgId(orgId);
                Customer customerB = Customer.builder().id(customerBId).name("Riyas").phone("7012120844").build();
                customerB.setClientId(clientId);
                customerB.setOrgId(orgId);

                Order order = Order.builder()
                                .id(orderId)
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .customerIds(new ObjectMapper().readTree("""
                                                [
                                                  {"id":"%s","name":"Rahul","phone":"123456"},
                                                  {"id":"%s","name":"Riyas","phone":"7012120844"}
                                                ]
                                                """.formatted(customerAId, customerBId)))
                                .build();

                when(sequenceService.generateNextSequence(DocumentType.SALE_ORDER)).thenReturn("SO-1");
                when(customerRepository.findByIdAndClientId(customerAId, clientId)).thenReturn(Optional.of(customerA));
                when(customerRepository.findByIdAndClientId(customerBId, clientId)).thenReturn(Optional.of(customerB));
                when(customerRepository.save(any(Customer.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any()))
                                .thenReturn(List.of(customerA, customerB));

                Order saved = orderService.createOrder(order);

                assertThat(saved.getCustomerId()).isEqualTo(customerAId);
                assertThat(saved.getCustomers()).extracting("id").containsExactly(customerAId, customerBId);
                assertThat(customerA.getOrderLinks()).singleElement().satisfies(link -> {
                        assertThat(link.getOrderId()).isEqualTo(orderId);
                        assertThat(link.getIsPrimary()).isTrue();
                });
                assertThat(customerB.getOrderLinks()).singleElement().satisfies(link -> {
                        assertThat(link.getOrderId()).isEqualTo(orderId);
                        assertThat(link.getIsPrimary()).isFalse();
                });
        }

        @Test
        void createCreditOrderLinksCustomerAfterOrderIdIsGenerated() {
                UUID generatedOrderId = UUID.randomUUID();
                UUID linkedCustomerId = UUID.randomUUID();
                UUID creditCustomerId = UUID.randomUUID();

                Customer linkedCustomer = Customer.builder()
                                .id(linkedCustomerId)
                                .name("Ravi")
                                .phone("1234567890")
                                .build();
                linkedCustomer.setClientId(clientId);
                linkedCustomer.setOrgId(orgId);

                CreditCustomer creditCustomer = CreditCustomer.builder()
                                .id(creditCustomerId)
                                .linkedCustomerId(linkedCustomerId)
                                .name("Ravi")
                                .phone("1234567890")
                                .status("ACTIVE")
                                .isactive("Y")
                                .build();
                creditCustomer.setClientId(clientId);
                creditCustomer.setOrgId(orgId);

                Order order = Order.builder()
                                .orderStatus("COMPLETED")
                                .paymentStatus("PENDING")
                                .isCredit(true)
                                .creditCustomerId(creditCustomerId)
                                .grandTotal(new BigDecimal("118.00"))
                                .totalTaxAmount(new BigDecimal("18.00"))
                                .build();

                when(sequenceService.generateNextSequence(DocumentType.SALE_ORDER)).thenReturn("SO-CREDIT");
                when(sequenceService.generateNextSequence(DocumentType.CUSTOMER_INVOICE)).thenReturn("INV-CREDIT");
                when(configurationService.getConfiguration())
                                .thenReturn(ConfigurationDto.builder().creditEnabled(true).build());
                when(configurationService.getEffectiveConfigurationForBranch(orgId))
                                .thenReturn(ConfigurationDto.builder().creditEnabled(true).build());
                when(creditCustomerRepository.findByIdAndClientId(creditCustomerId, clientId))
                                .thenReturn(Optional.of(creditCustomer));
                when(customerRepository.findByIdAndClientId(linkedCustomerId, clientId))
                                .thenReturn(Optional.of(linkedCustomer));
                when(customerRepository.save(any(Customer.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
                        Order saved = invocation.getArgument(0);
                        if (saved.getId() == null) {
                                saved.setId(generatedOrderId);
                        }
                        return saved;
                });
                when(invoiceRepository.findByOrderId(generatedOrderId)).thenReturn(List.of());
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any()))
                                .thenReturn(List.of(linkedCustomer));

                Order saved = orderService.createOrder(order);

                assertThat(saved.getId()).isEqualTo(generatedOrderId);
                assertThat(saved.getCustomerId()).isEqualTo(linkedCustomerId);
                assertThat(saved.getCustomerName()).isEqualTo("Ravi");
                assertThat(saved.getIsCredit()).isTrue();
                assertThat(saved.getCreditCustomerId()).isEqualTo(creditCustomerId);
                assertThat(linkedCustomer.getOrderLinks()).singleElement().satisfies(link -> {
                        assertThat(link.getOrderId()).isEqualTo(generatedOrderId);
                        assertThat(link.getIsPrimary()).isTrue();
                });
        }

        @Test
        void settleOrderWithDiscountReplacesInvoiceJournalForCorrectedInvoiceAmount() {
                UUID orderId = UUID.randomUUID();
                UUID invoiceId = UUID.randomUUID();

                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .grandTotal(new BigDecimal("118.00"))
                                .totalTaxAmount(new BigDecimal("18.00"))
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);

                Invoice invoice = Invoice.builder()
                                .id(invoiceId)
                                .orderId(orderId)
                                .invoiceNo("INV-1")
                                .status("UNPAID")
                                .docStatus("COMPLETED")
                                .isPaid(false)
                                .totalAmount(new BigDecimal("118.00"))
                                .amountDue(new BigDecimal("118.00"))
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-1");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setDiscountAmount(new BigDecimal("50.00"));
                request.setAmountPaid(new BigDecimal("68.00"));

                Order settled = orderService.settleOrder(orderId, request);

                assertThat(settled.getGrandTotal()).isEqualByComparingTo("68.00");
                assertThat(settled.getTotalDiscountAmount()).isEqualByComparingTo("50.00");
                verify(accountingPostingService).replaceInvoiceJournal(order, invoice,
                                "Invoice amount corrected after discount/roundoff");
                verify(accountingPostingService, never()).reverseInvoice(eq(invoice),
                                eq("Invoice amount corrected after discount/roundoff"));
        }

        @Test
        void settleOrderWithRoundOffSucceeds() {
                UUID orderId = UUID.randomUUID();
                UUID invoiceId = UUID.randomUUID();

                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .grandTotal(new BigDecimal("100.40"))
                                .totalAmount(new BigDecimal("100.40"))
                                .totalTaxAmount(new BigDecimal("10.00"))
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);

                Invoice invoice = Invoice.builder()
                                .id(invoiceId)
                                .orderId(orderId)
                                .invoiceNo("INV-1")
                                .status("UNPAID")
                                .docStatus("COMPLETED")
                                .isPaid(false)
                                .totalAmount(new BigDecimal("100.40"))
                                .amountDue(new BigDecimal("100.40"))
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-1");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setRoundOffAmount(new BigDecimal("-0.40"));
                request.setAmountPaid(new BigDecimal("100.00"));

                Order settled = orderService.settleOrder(orderId, request);

                assertThat(settled.getGrandTotal()).isEqualByComparingTo("100.00");
                assertThat(invoice.getTotalAmount()).isEqualByComparingTo("100.40");
                // Round-off is part of the payable total, so a fully paid bill must be PAID with zero due.
                assertThat(invoice.getStatus()).isEqualTo("PAID");
                assertThat(invoice.getIsPaid()).isTrue();
                assertThat(invoice.getAmountDue()).isEqualByComparingTo("0");
        }

        @Test
        void createOrderWithRoundOffAndMixedPaymentSucceeds() {
                UUID orderId = UUID.randomUUID();

                Order order = Order.builder()
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("COMPLETED")
                                .paymentStatus("PAID")
                                .grandTotal(new BigDecimal("100.00"))
                                .totalTaxAmount(new BigDecimal("10.00"))
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                order.setRoundOffAmount(new BigDecimal("-0.40"));
                order.setAmountPaid(new BigDecimal("100.00"));

                CreateOrderRequest.PaymentSplitRequest split = new CreateOrderRequest.PaymentSplitRequest();
                split.setPaymentMethod("CASH");
                split.setAmount(new BigDecimal("100.00"));
                order.setPaymentSplits(List.of(split));

                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
                        Order arg = invocation.getArgument(0);
                        arg.setId(orderId);
                        return arg;
                });

                java.util.List<Invoice> invoiceList = new java.util.ArrayList<>();
                when(invoiceRepository.findByOrderId(orderId)).thenAnswer(invocation -> invoiceList);
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> {
                        Invoice inv = invocation.getArgument(0);
                        if (!invoiceList.contains(inv)) {
                                invoiceList.add(inv);
                        }
                        return inv;
                });

                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-1");
                when(sequenceService.generateNextSequence(DocumentType.CUSTOMER_INVOICE)).thenReturn("INV-1");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                Order created = orderService.createOrder(order);

                assertThat(created.getGrandTotal()).isEqualByComparingTo("100.00");

                assertThat(invoiceList).hasSize(1);
                Invoice savedInvoice = invoiceList.get(0);
                assertThat(savedInvoice.getTotalAmount()).isEqualByComparingTo("100.40");
        }

        @Test
        void settleOrderWithAlreadyRoundedGrandTotalSucceeds() {
                UUID orderId = UUID.randomUUID();
                UUID invoiceId = UUID.randomUUID();

                // Simulate order state after the PUT request: grandTotal is 10568.00 (rounded),
                // but totalAmount is 10567.60 (unrounded)
                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .grandTotal(new BigDecimal("10568.00"))
                                .totalAmount(new BigDecimal("10567.60"))
                                .totalTaxAmount(new BigDecimal("960.69"))
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);

                // Simulate invoice generated by PUT request: it used grandTotal as total
                // because roundOff was null, so its total is 10568.00
                Invoice invoice = Invoice.builder()
                                .id(invoiceId)
                                .orderId(orderId)
                                .invoiceNo("INV-1")
                                .status("UNPAID")
                                .docStatus("COMPLETED")
                                .isPaid(false)
                                .totalAmount(new BigDecimal("10568.00"))
                                .amountDue(new BigDecimal("10568.00"))
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-1");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setRoundOffAmount(new BigDecimal("0.40"));
                request.setAmountPaid(new BigDecimal("10568.00"));

                Order settled = orderService.settleOrder(orderId, request);

                // Grand total should remain 10568.00 (not became 10568.40)
                assertThat(settled.getGrandTotal()).isEqualByComparingTo("10568.00");
                // Invoice total should be corrected to the unrounded total 10567.60
                assertThat(invoice.getTotalAmount()).isEqualByComparingTo("10567.60");
        }

        @Test
        void cancelPaidSaleVoidsInvoicePaymentAndReversesAccountingChain() {
                UUID orderId = UUID.randomUUID();
                UUID invoiceId = UUID.randomUUID();
                UUID paymentId = UUID.randomUUID();

                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("COMPLETED")
                                .paymentStatus("PAID")
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);

                Invoice invoice = Invoice.builder()
                                .id(invoiceId)
                                .orderId(orderId)
                                .invoiceNo("INV-1")
                                .status("PAID")
                                .docStatus("COMPLETED")
                                .isPaid(true)
                                .totalAmount(new java.math.BigDecimal("118.00"))
                                .amountDue(java.math.BigDecimal.ZERO)
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                Payment payment = Payment.builder()
                                .id(paymentId)
                                .orderId(orderId)
                                .paymentType(PaymentType.INBOUND)
                                .paymentMethod("CASH")
                                .amountPaid(new java.math.BigDecimal("118.00"))
                                .docStatus("COMPLETED")
                                .isactive("Y")
                                .build();
                payment.setClientId(clientId);
                payment.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(paymentRepository.findByOrderId(orderId)).thenReturn(List.of(payment));
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                OrderCancelRequest request = new OrderCancelRequest();
                request.setReason("Wrong sale");

                Order cancelled = orderService.cancelOrder(orderId, request);

                assertThat(cancelled.getOrderStatus()).isEqualTo("CANCELLED");
                assertThat(cancelled.getPaymentStatus()).isEqualTo("VOID");
                assertThat(invoice.getStatus()).isEqualTo("VOID");
                assertThat(invoice.getDocStatus()).isEqualTo("VOIDED");
                assertThat(invoice.getIsPaid()).isFalse();
                assertThat(invoice.getAmountDue()).isEqualByComparingTo("0.00");
                assertThat(payment.getDocStatus()).isEqualTo("VOIDED");
                assertThat(payment.getIsactive()).isEqualTo("N");
                verify(accountingPostingService).reverseInvoice(invoice, "Order cancelled");
                verify(accountingPostingService).reversePayment(payment, "Order cancelled");
                verify(accountingPostingService).reverseSaleCogs(order, "Order cancelled");
        }

        @Test
        void getOrderResolvesToActiveCounterpartWhenVoided() {
                UUID voidedOrderId = UUID.randomUUID();
                UUID activeOrderId = UUID.randomUUID();
                String orderNo = "ORD-001";

                Order voidedOrder = Order.builder()
                                .id(voidedOrderId)
                                .orderNo(orderNo + "_VOID_0")
                                .orderStatus("VOID")
                                .isactive("N")
                                .build();
                voidedOrder.setClientId(clientId);
                voidedOrder.setOrgId(orgId);

                Order activeOrder = Order.builder()
                                .id(activeOrderId)
                                .orderNo(orderNo)
                                .orderStatus("COMPLETED")
                                .isactive("Y")
                                .build();
                activeOrder.setClientId(clientId);
                activeOrder.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(eq(voidedOrderId), eq(clientId), eq(orgId)))
                                .thenReturn(Optional.of(voidedOrder));
                when(orderRepository.findActiveByOrderNoAndClientIdAndOrgId(eq(orderNo), eq(clientId), eq(orgId)))
                                .thenReturn(Optional.of(activeOrder));

                Order result = orderService.getOrder(voidedOrderId);

                assertThat(result).isNotNull();
                assertThat(result.getId()).isEqualTo(activeOrderId);
                assertThat(result.getOrderNo()).isEqualTo(orderNo);
                assertThat(result.getOrderStatus()).isEqualTo("COMPLETED");
        }

        @Test
        void settleKitchenOrderWithRoundOffAppliedSucceeds() {
                UUID orderId = UUID.randomUUID();
                UUID invoiceId = UUID.randomUUID();

                // Create active order lines with unrounded total: 9550.60
                com.restaurant.pos.order.domain.OrderLine line = com.restaurant.pos.order.domain.OrderLine.builder()
                                .lineTotal(new BigDecimal("9550.60"))
                                .isactive("Y")
                                .build();

                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .grandTotal(new BigDecimal("9551.00")) // Rounded Grand Total
                                .totalAmount(new BigDecimal("9551.00")) // Rounded Total Amount
                                .totalTaxAmount(new BigDecimal("868.23"))
                                .lines(new java.util.ArrayList<>(List.of(line)))
                                .build();
                line.setOrder(order);
                order.setClientId(clientId);
                order.setOrgId(orgId);

                Invoice invoice = Invoice.builder()
                                .id(invoiceId)
                                .orderId(orderId)
                                .invoiceNo("INV-1")
                                .status("UNPAID")
                                .docStatus("COMPLETED")
                                .isPaid(false)
                                .totalAmount(new BigDecimal("9551.00"))
                                .amountDue(new BigDecimal("9551.00"))
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-1");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setRoundOffAmount(new BigDecimal("0.40"));
                request.setAmountPaid(new BigDecimal("9551.00"));

                Order settled = orderService.settleOrder(orderId, request);

                // Grand total should remain 9551.00 (not 9551.40)
                assertThat(settled.getGrandTotal()).isEqualByComparingTo("9551.00");
                // Invoice total should be corrected to the unrounded total 9550.60
                assertThat(invoice.getTotalAmount()).isEqualByComparingTo("9550.60");
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        private List<Specification<Order>> capturedSalesHistorySpecs(int count) {
                ArgumentCaptor<Specification<Order>> specCaptor = ArgumentCaptor.forClass((Class) Specification.class);
                verify(orderRepository, times(count)).findAll(specCaptor.capture(), any(Pageable.class));
                return specCaptor.getAllValues();
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        private void assertSpecificationFiltersOrg(Specification<Order> spec, UUID expectedOrgId) {
                CriteriaProbe probe = criteriaProbe();

                spec.toPredicate(probe.root, probe.query, probe.cb);

                verify(probe.cb).equal(any(Expression.class), eq(expectedOrgId));
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        private void assertSpecificationDoesNotFilterOrg(Specification<Order> spec) {
                CriteriaProbe probe = criteriaProbe();

                spec.toPredicate(probe.root, probe.query, probe.cb);

                verify(probe.root, never()).get("orgId");
        }

        @SuppressWarnings({ "rawtypes", "unchecked" })
        private CriteriaProbe criteriaProbe() {
                Root<Order> root = mock(Root.class);
                CriteriaQuery query = mock(CriteriaQuery.class);
                CriteriaBuilder cb = mock(CriteriaBuilder.class);
                Path path = mock(Path.class);
                Expression<String> loweredExpression = mock(Expression.class);
                Predicate predicate = mock(Predicate.class);

                when(root.get(anyString())).thenReturn(path);
                when(cb.equal(any(Expression.class), any())).thenReturn(predicate);
                when(cb.notEqual(any(Expression.class), any())).thenReturn(predicate);
                when(cb.greaterThanOrEqualTo(any(Expression.class), any(Instant.class))).thenReturn(predicate);
                when(cb.lessThanOrEqualTo(any(Expression.class), any(Instant.class))).thenReturn(predicate);
                when(cb.lower(any(Expression.class))).thenReturn(loweredExpression);
                when(cb.like(any(Expression.class), anyString(), eq('\\'))).thenReturn(predicate);
                when(cb.or(any(Predicate[].class))).thenReturn(predicate);
                when(cb.and(any(Predicate[].class))).thenReturn(predicate);

                return new CriteriaProbe(root, query, cb);
        }

        private record CriteriaProbe(Root<Order> root, CriteriaQuery query, CriteriaBuilder cb) {
        }

        @Test
        void settleOrderAttachesCustomerFromSettleRequestWhenNoCustomerExists() {
                UUID orderId = UUID.randomUUID();
                UUID customerId = UUID.randomUUID();

                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-KITCHEN-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .grandTotal(new BigDecimal("200.00"))
                                .totalTaxAmount(BigDecimal.ZERO)
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                // No customer attached (simulating kitchen order)

                Customer testCustomer = Customer.builder()
                                .id(customerId)
                                .name("Test Customer")
                                .phone("9876543210")
                                .customerCategory("REGULAR")
                                .orderLinks(new java.util.ArrayList<>())
                                .build();
                testCustomer.setClientId(clientId);

                Invoice invoice = Invoice.builder()
                                .id(UUID.randomUUID())
                                .orderId(orderId)
                                .invoiceNo("INV-K1")
                                .status("UNPAID")
                                .docStatus("COMPLETED")
                                .isPaid(false)
                                .totalAmount(new BigDecimal("200.00"))
                                .amountDue(new BigDecimal("200.00"))
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-K1");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());
                when(customerRepository.findByIdAndClientId(eq(customerId), eq(clientId)))
                                .thenReturn(Optional.of(testCustomer));
                when(customerRepository.save(any(Customer.class))).thenAnswer(invocation -> invocation.getArgument(0));

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setAmountPaid(new BigDecimal("200.00"));
                request.setCustomerId(customerId);
                request.setCustomerName("Test Customer");
                request.setCustomerPhone("9876543210");

                Order settled = orderService.settleOrder(orderId, request);

                assertThat(settled.getCustomerId()).isEqualTo(customerId);
                assertThat(settled.getCustomerName()).isEqualTo("Test Customer");
                assertThat(settled.getOrderStatus()).isEqualTo("COMPLETED");
                assertThat(settled.getPaymentStatus()).isEqualTo("PAID");
        }

        @Test
        void settleOrderCreatesAndAttachesNewCustomerWhenCustomerDoesNotExistYet() {
                UUID orderId = UUID.randomUUID();
                UUID generatedCustomerId = UUID.randomUUID();

                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-KITCHEN-NEWCUST")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .grandTotal(new BigDecimal("150.00"))
                                .totalTaxAmount(BigDecimal.ZERO)
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);

                Invoice invoice = Invoice.builder()
                                .id(UUID.randomUUID())
                                .orderId(orderId)
                                .invoiceNo("INV-K2")
                                .status("UNPAID")
                                .docStatus("COMPLETED")
                                .isPaid(false)
                                .totalAmount(new BigDecimal("150.00"))
                                .amountDue(new BigDecimal("150.00"))
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-K2");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());
                when(customerRepository.findFirstByPhoneAndClientIdOrderByCreatedAtAsc(eq("9111222333"), eq(clientId)))
                                .thenReturn(Optional.empty());
                Customer[] savedCustomer = new Customer[1];
                when(customerRepository.save(any(Customer.class))).thenAnswer(invocation -> {
                        Customer c = invocation.getArgument(0);
                        if (c.getId() == null) {
                                c.setId(generatedCustomerId);
                        }
                        savedCustomer[0] = c;
                        return c;
                });
                // Settle re-links customers by id after saving the new one; the saved row must be findable.
                when(customerRepository.findByIdAndClientId(generatedCustomerId, clientId))
                                .thenAnswer(invocation -> Optional.ofNullable(savedCustomer[0]));

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setAmountPaid(new BigDecimal("150.00"));
                request.setCustomerId(null); // No customerId provided (new customer entered)
                request.setCustomerName("Brand New Customer");
                request.setCustomerPhone("9111222333");

                Order settled = orderService.settleOrder(orderId, request);

                assertThat(settled.getCustomerId()).isEqualTo(generatedCustomerId);
                assertThat(settled.getCustomerName()).isEqualTo("Brand New Customer");
                assertThat(settled.getCustomerPhone()).isEqualTo("9111222333");
                assertThat(settled.getOrderStatus()).isEqualTo("COMPLETED");
                assertThat(settled.getPaymentStatus()).isEqualTo("PAID");
        }

        @Test
        void computeLoyaltyEligibleAmount_creditCustomerPaidByCash_earnsNothing() {
                Order order = new Order();
                order.setId(UUID.randomUUID());
                order.setIsCredit(false);
                order.setReference("CASH");
                order.setCreditCustomerId(UUID.randomUUID());
                order.setTotalAmount(new BigDecimal("500.00"));

                assertThat(orderService.computeLoyaltyEligibleAmount(order)).isEqualByComparingTo(BigDecimal.ZERO);
        }

        @Test
        void computeLoyaltyEligibleAmount_regularCashSale_isEligible() {
                Order order = new Order();
                order.setId(UUID.randomUUID());
                order.setIsCredit(false);
                order.setReference("CASH");
                order.setTotalAmount(new BigDecimal("500.00"));

                assertThat(orderService.computeLoyaltyEligibleAmount(order)).isEqualByComparingTo("500.00");
        }

        private Order billedSaleWithCustomer(UUID orderId, UUID customerId) {
                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-LOYALTY")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .customerId(customerId)
                                .grandTotal(new BigDecimal("150.00"))
                                .totalTaxAmount(BigDecimal.ZERO)
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                return order;
        }

        @Test
        void settleOrder_failsWithReason_whenLoyaltyRedemptionFails() {
                UUID orderId = UUID.randomUUID();
                UUID customerId = UUID.randomUUID();
                billedSaleWithCustomer(orderId, customerId);
                when(loyaltyCommandService.redeemPoints(customerId, orderId, 100))
                                .thenThrow(new com.restaurant.pos.common.exception.BusinessException(
                                                "Insufficient points. Available: 80"));

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setRedeemPoints(100);
                request.setLoyaltyAmount(new BigDecimal("10.00"));

                org.assertj.core.api.Assertions.assertThatThrownBy(() -> orderService.settleOrder(orderId, request))
                                .isInstanceOf(com.restaurant.pos.common.exception.BusinessException.class)
                                .hasMessage("Insufficient points. Available: 80");
                verify(orderRepository, never()).save(any(Order.class));
        }

        @Test
        void settleOrder_rejectsClientLoyaltyDiscountThatDoesNotMatchServer() {
                UUID orderId = UUID.randomUUID();
                UUID customerId = UUID.randomUUID();
                billedSaleWithCustomer(orderId, customerId);
                when(loyaltyCommandService.redeemPoints(customerId, orderId, 100))
                                .thenReturn(com.restaurant.pos.loyalty.command.RedemptionResult.applied(new BigDecimal("10.00")));

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setRedeemPoints(100);
                request.setLoyaltyAmount(new BigDecimal("50.00"));

                org.assertj.core.api.Assertions.assertThatThrownBy(() -> orderService.settleOrder(orderId, request))
                                .isInstanceOf(com.restaurant.pos.common.exception.BusinessException.class)
                                .hasMessageContaining("Loyalty discount mismatch");
                verify(orderRepository, never()).save(any(Order.class));
        }

        @Test
        void settleOrder_rejectsLoyaltyRedemptionOnCreditSale() {
                UUID orderId = UUID.randomUUID();
                UUID customerId = UUID.randomUUID();
                billedSaleWithCustomer(orderId, customerId);

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CREDIT");
                request.setRedeemPoints(100);
                request.setLoyaltyAmount(new BigDecimal("10.00"));

                org.assertj.core.api.Assertions.assertThatThrownBy(() -> orderService.settleOrder(orderId, request))
                                .isInstanceOf(com.restaurant.pos.common.exception.BusinessException.class)
                                .hasMessageContaining("credit sales");
                verify(loyaltyCommandService, never()).redeemPoints(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        }

        @Test
        void settlingMultiTableOrder_releasesAllLinkedTables() {
                UUID orderId = UUID.randomUUID();
                UUID tableId = UUID.randomUUID();
                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("BILLED")
                                .paymentStatus("PENDING")
                                .tableId(tableId)
                                .grandTotal(new BigDecimal("100.00"))
                                .totalAmount(new BigDecimal("100.00"))
                                .totalTaxAmount(new BigDecimal("10.00"))
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);

                Invoice invoice = Invoice.builder()
                                .id(UUID.randomUUID())
                                .orderId(orderId)
                                .invoiceNo("INV-1")
                                .status("UNPAID")
                                .docStatus("COMPLETED")
                                .isPaid(false)
                                .totalAmount(new BigDecimal("100.00"))
                                .amountDue(new BigDecimal("100.00"))
                                .build();
                invoice.setClientId(clientId);
                invoice.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(invoiceRepository.findByOrderId(orderId)).thenReturn(List.of(invoice));
                when(invoiceRepository.save(any(Invoice.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.INBOUND_PAYMENT)).thenReturn("PAY-1");
                when(paymentRepository.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                OrderSettleRequest request = new OrderSettleRequest();
                request.setPaymentMethod("CASH");
                request.setAmountPaid(new BigDecimal("100.00"));

                orderService.settleOrder(orderId, request);

                verify(orderTableService).releaseAll(order);
                verify(orderTableService, never()).occupyAll(any());
        }

        @Test
        void cancellingMultiTableOrder_releasesAllLinkedTables() {
                UUID orderId = UUID.randomUUID();
                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .tableId(UUID.randomUUID())
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                orderService.cancelOrder(orderId, new OrderCancelRequest());

                verify(orderTableService).releaseAll(order);
        }

        @Test
        void movingTable_changesOnlyThePrimaryTable() {
                UUID orderId = UUID.randomUUID();
                UUID oldTableId = UUID.randomUUID();
                UUID newTableId = UUID.randomUUID();
                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .tableId(oldTableId)
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                com.restaurant.pos.table.domain.RestaurantTable target = com.restaurant.pos.table.domain.RestaurantTable
                                .builder().id(newTableId).tableNumber("T2").status("AVAILABLE").build();

                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(tableRepository.findByIdAndClientIdAndOrgId(newTableId, clientId, orgId))
                                .thenReturn(Optional.of(target));

                OrderMoveTableRequest request = new OrderMoveTableRequest();
                request.setTableId(newTableId);
                orderService.moveTable(orderId, request);

                verify(orderTableService).replacePrimary(order, target);
                verify(orderTableService, never()).releaseAll(any());
                verify(orderTableService, never()).unlinkTable(any(), any());
                verify(orderTableService, never()).linkTable(any(), any());
        }

        @Test
        void creatingDineInOrder_registersPrimaryRow() {
                UUID tableId = UUID.randomUUID();
                com.restaurant.pos.table.domain.RestaurantTable table = com.restaurant.pos.table.domain.RestaurantTable
                                .builder().id(tableId).tableNumber("T1").status("AVAILABLE").build();
                table.setOrgId(orgId);
                Order order = Order.builder()
                                .id(UUID.randomUUID())
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .tableId(tableId)
                                .build();

                when(sequenceService.generateNextSequence(DocumentType.SALE_ORDER)).thenReturn("SO-1");
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());
                when(tableRepository.findByIdAndClientIdAndOrgId(tableId, clientId, orgId))
                                .thenReturn(Optional.of(table));

                Order saved = orderService.createOrder(order);

                verify(orderTableService).registerPrimary(saved, table);
        }

        private Order dineInOrderWithAdditionalTables(UUID primaryTableId, List<UUID> additionalTableIds) {
                com.restaurant.pos.table.domain.RestaurantTable table = com.restaurant.pos.table.domain.RestaurantTable
                                .builder().id(primaryTableId).tableNumber("T4").status("AVAILABLE").build();
                table.setOrgId(orgId);
                Order order = Order.builder()
                                .id(UUID.randomUUID())
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .tableId(primaryTableId)
                                .additionalTableIds(additionalTableIds)
                                .build();
                when(sequenceService.generateNextSequence(DocumentType.SALE_ORDER)).thenReturn("SO-1");
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());
                when(tableRepository.findByIdAndClientIdAndOrgId(primaryTableId, clientId, orgId))
                                .thenReturn(Optional.of(table));
                return order;
        }

        @Test
        void createOrder_withAdditionalTableIds_linksAllTables() {
                UUID primary = UUID.randomUUID();
                UUID second = UUID.randomUUID();
                UUID third = UUID.randomUUID();
                Order order = dineInOrderWithAdditionalTables(primary, List.of(second, third));

                Order saved = orderService.createOrder(order);

                org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(orderTableService);
                inOrder.verify(orderTableService).registerPrimary(eq(saved), any());
                inOrder.verify(orderTableService).linkTable(saved, second);
                inOrder.verify(orderTableService).linkTable(saved, third);
                inOrder.verify(orderTableService).occupyAll(saved);
        }

        @Test
        void createOrder_rejectsDuplicateOrOccupiedAdditionalTable() {
                UUID primary = UUID.randomUUID();
                UUID second = UUID.randomUUID();

                assertThatThrownBy(() -> orderService
                                .createOrder(dineInOrderWithAdditionalTables(primary, List.of(second, second))))
                                .isInstanceOf(BusinessException.class);
                assertThatThrownBy(() -> orderService
                                .createOrder(dineInOrderWithAdditionalTables(primary, List.of(primary))))
                                .isInstanceOf(BusinessException.class);
                verify(orderRepository, never()).save(any(Order.class));
                verify(orderTableService, never()).linkTable(any(), any());

                // A table already taken by another order: linkTable throws and the failure propagates
                // out of the @Transactional createOrder, which rolls the saved order back.
                when(orderTableService.linkTable(any(), eq(second)))
                                .thenThrow(new BusinessException("Table T5 is currently linked to another order."));
                assertThatThrownBy(() -> orderService
                                .createOrder(dineInOrderWithAdditionalTables(primary, List.of(second))))
                                .isInstanceOf(BusinessException.class)
                                .hasMessageContaining("currently linked");
        }

        @Test
        void addTable_onCancelledOrder_isRejected() {
                UUID orderId = UUID.randomUUID();
                Order order = Order.builder()
                                .id(orderId)
                                .orderType(OrderType.SALE)
                                .orderStatus("CANCELLED")
                                .paymentStatus("PENDING")
                                .tableId(UUID.randomUUID())
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                com.restaurant.pos.order.dto.OrderAddTableRequest request = new com.restaurant.pos.order.dto.OrderAddTableRequest();
                request.setTableId(UUID.randomUUID());

                assertThatThrownBy(() -> orderService.addTable(orderId, request))
                                .isInstanceOf(IllegalStateException.class)
                                .hasMessageContaining("cancelled");
                verify(orderTableService, never()).linkTable(any(), any());
        }

        @Test
        void addTable_onOpenOrder_linksTableAndRefreshesStatus() {
                UUID orderId = UUID.randomUUID();
                UUID primary = UUID.randomUUID();
                UUID extra = UUID.randomUUID();
                Order order = Order.builder()
                                .id(orderId)
                                .orderType(OrderType.SALE)
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .tableId(primary)
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                com.restaurant.pos.order.dto.OrderAddTableRequest request = new com.restaurant.pos.order.dto.OrderAddTableRequest();
                request.setTableId(extra);
                orderService.addTable(orderId, request);

                verify(orderTableService).linkTable(order, extra);
                verify(orderTableService).occupyAll(order);
        }

        @Test
        void removeTable_rejectsPrimary() {
                UUID orderId = UUID.randomUUID();
                UUID primary = UUID.randomUUID();
                Order order = Order.builder()
                                .id(orderId)
                                .orderType(OrderType.SALE)
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .tableId(primary)
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());

                assertThatThrownBy(() -> orderService.removeTable(orderId, primary))
                                .isInstanceOf(BusinessException.class)
                                .hasMessageContaining("primary");
                verify(orderTableService, never()).unlinkTable(any(), any());
        }

        private final UUID lineKey = UUID.randomUUID();

        private Order editableOrderWithTable(UUID orderId, UUID tableId, UUID productId) {
                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("SO-1")
                                .orderType(OrderType.SALE)
                                .orderStatus("KITCHEN")
                                .paymentStatus("PENDING")
                                .revisionNumber(0)
                                .tableId(tableId)
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                order.addLine(com.restaurant.pos.order.domain.OrderLine.builder()
                                .productId(productId)
                                .clientLineId(lineKey)
                                .productName("Tea")
                                .quantity(BigDecimal.ONE)
                                .unitPrice(new BigDecimal("10.00"))
                                .build());
                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));
                when(sequenceService.generateNextSequence(DocumentType.SALE_ORDER)).thenReturn("SO-1");
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());
                return order;
        }

        private Order revisionUpdates(UUID tableId, UUID productId, String orderStatus, String paymentStatus) {
                Order updates = Order.builder()
                                .orderStatus(orderStatus)
                                .paymentStatus(paymentStatus)
                                .tableId(tableId)
                                .build();
                updates.addLine(com.restaurant.pos.order.domain.OrderLine.builder()
                                .productId(productId)
                                .clientLineId(lineKey)
                                .productName("Tea")
                                .quantity(BigDecimal.valueOf(2))
                                .unitPrice(new BigDecimal("10.00"))
                                .build());
                return updates;
        }

        @Test
        void editingOrder_transfersTableLinksToRevisionBeforeTableStatusIsApplied() {
                UUID orderId = UUID.randomUUID();
                UUID tableId = UUID.randomUUID();
                UUID productId = UUID.randomUUID();
                editableOrderWithTable(orderId, tableId, productId);
                com.restaurant.pos.table.domain.RestaurantTable table = com.restaurant.pos.table.domain.RestaurantTable
                                .builder().id(tableId).tableNumber("T1").status("OCCUPIED").build();
                when(tableRepository.findByIdAndClientIdAndOrgId(tableId, clientId, orgId))
                                .thenReturn(Optional.of(table));

                Order revised = orderService.updateOrder(orderId,
                                revisionUpdates(tableId, productId, "KITCHEN", "PENDING"));

                org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(orderTableService);
                inOrder.verify(orderTableService).transferLinks(orderId, revised);
                inOrder.verify(orderTableService).replacePrimary(revised, table);
                inOrder.verify(orderTableService).occupyAll(revised);
                verify(orderTableService, never()).releaseAll(any());
        }

        @Test
        void editingOrder_toSettledRevision_skipsPrimaryReplaceAndReleasesLinks() {
                UUID orderId = UUID.randomUUID();
                UUID tableId = UUID.randomUUID();
                UUID productId = UUID.randomUUID();
                editableOrderWithTable(orderId, tableId, productId);
                com.restaurant.pos.table.domain.RestaurantTable table = com.restaurant.pos.table.domain.RestaurantTable
                                .builder().id(tableId).tableNumber("T1").status("OCCUPIED").build();
                when(tableRepository.findByIdAndClientIdAndOrgId(tableId, clientId, orgId))
                                .thenReturn(Optional.of(table));

                Order revised = orderService.updateOrder(orderId,
                                revisionUpdates(tableId, productId, "CANCELLED", "PENDING"));

                org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(orderTableService);
                inOrder.verify(orderTableService).transferLinks(orderId, revised);
                inOrder.verify(orderTableService).releaseAll(revised);
                verify(orderTableService, never()).replacePrimary(any(), any());
        }

        private Order stubOrder(String status) {
                UUID orderId = UUID.randomUUID();
                Order order = Order.builder()
                                .id(orderId)
                                .orderNo("ORD-" + status)
                                .orderType(OrderType.SALE)
                                .orderStatus(status)
                                .paymentStatus("PENDING")
                                .tableId(UUID.randomUUID())
                                .build();
                order.setClientId(clientId);
                order.setOrgId(orgId);
                when(orderRepository.findByIdAndClientIdAndOrgId(orderId, clientId, orgId))
                                .thenReturn(Optional.of(order));
                when(customerRepository.findByClientIdAndOrderLink(eq(clientId), any(), any())).thenReturn(List.of());
                return order;
        }

        @Test
        void ensureOrderCanChange_rejectsMergedOrder() {
                Order merged = stubOrder("MERGED");

                for (String action : List.of("bill", "settle", "cancel", "move", "add a table to")) {
                        assertThatThrownBy(() -> orderService.ensureOrderCanChange(merged, action))
                                        .isInstanceOf(IllegalStateException.class)
                                        .hasMessage("Cannot " + action + " a merged order");
                }
        }

        @Test
        void mergedOrder_cannotBeBilledSettledEditedOrStatusPatched() {
                Order merged = stubOrder("MERGED");
                UUID id = merged.getId();

                assertThatThrownBy(() -> orderService.billOrder(id))
                                .isInstanceOf(IllegalStateException.class).hasMessageContaining("merged");
                assertThatThrownBy(() -> orderService.settleOrder(id, new com.restaurant.pos.order.dto.OrderSettleRequest()))
                                .isInstanceOf(IllegalStateException.class).hasMessageContaining("merged");
                assertThatThrownBy(() -> orderService.completeCreditOrder(id,
                                new com.restaurant.pos.order.dto.OrderCreditCompletionRequest()))
                                .isInstanceOf(IllegalStateException.class).hasMessageContaining("merged");
                Order edit = Order.builder().lines(new java.util.ArrayList<>(List.of(com.restaurant.pos.order.domain.OrderLine.builder()
                                .productId(UUID.randomUUID()).quantity(BigDecimal.ONE).unitPrice(BigDecimal.TEN).build())))
                                .build();
                assertThatThrownBy(() -> orderService.updateOrder(id, edit))
                                .isInstanceOf(IllegalStateException.class).hasMessageContaining("merged");
                assertThatThrownBy(() -> orderService.updateOrderStatus(id, null, "PAID", null))
                                .isInstanceOf(IllegalStateException.class).hasMessageContaining("merged");

                assertThat(merged.getOrderStatus()).isEqualTo("MERGED");
                assertThat(merged.getPaymentStatus()).isEqualTo("PENDING");
                verify(orderRepository, never()).save(any(Order.class));
                verify(orderRepository, never()).saveAndFlush(any(Order.class));
                verify(invoiceRepository, never()).save(any(Invoice.class));
                verify(paymentRepository, never()).save(any(Payment.class));
        }

        @Test
        void statusPatch_cannotMarkAnOrderMerged() {
                Order open = stubOrder("CONFIRMED");

                assertThatThrownBy(() -> orderService.updateOrderStatus(open.getId(), "MERGED"))
                                .isInstanceOf(BusinessException.class)
                                .hasMessageContaining("MERGED");
                assertThat(open.getOrderStatus()).isEqualTo("CONFIRMED");
        }

        // ── Merge: source invoice voided, target invoice re-synced ─────────

        private com.restaurant.pos.order.domain.OrderLine mergeLine(String name, String total) {
                return com.restaurant.pos.order.domain.OrderLine.builder()
                                .id(UUID.randomUUID()).productId(UUID.randomUUID()).productName(name)
                                .quantity(BigDecimal.ONE).unitPrice(new BigDecimal(total))
                                .taxAmount(new BigDecimal("5.00")).discountAmount(BigDecimal.ZERO)
                                .lineTotal(new BigDecimal(total)).taxableAmount(new BigDecimal(total))
                                .isactive("Y").build();
        }

        @Test
        void mergeSource_unpaidInvoiceIsReversedAndVoided() {
                Order source = stubOrder("MERGED");
                Invoice sourceInvoice = Invoice.builder().id(UUID.randomUUID()).orderId(source.getId())
                                .status("UNPAID").isPaid(false).totalAmount(new BigDecimal("250.00"))
                                .amountDue(new BigDecimal("250.00")).build();
                when(invoiceRepository.findByOrderId(source.getId())).thenReturn(List.of(sourceInvoice));

                orderService.voidUnpaidLinkedInvoices(source, "Order merged into ORD-T");

                verify(accountingPostingService).reverseInvoice(sourceInvoice, "Order merged into ORD-T");
                assertThat(sourceInvoice.getStatus()).isEqualTo("VOID");
                assertThat(sourceInvoice.getAmountDue()).isEqualByComparingTo("0");
                verify(invoiceRepository).save(sourceInvoice);
        }

        @Test
        void mergeTarget_openInvoiceIsResyncedToMergedTotalsAndGetsTheMovedLines() {
                Order target = stubOrder("CONFIRMED");
                com.restaurant.pos.order.domain.OrderLine own = mergeLine("Tea", "100.00");
                com.restaurant.pos.order.domain.OrderLine moved = mergeLine("Burger", "250.00");
                target.setLines(new java.util.ArrayList<>(List.of(own, moved)));
                target.setGrandTotal(new BigDecimal("350.00"));
                target.setRoundOffAmount(BigDecimal.ZERO);
                target.setTotalTaxAmount(new BigDecimal("10.00"));
                target.setGrossAmount(new BigDecimal("350.00"));
                target.setTotalDiscountAmount(BigDecimal.ZERO);

                Invoice targetInvoice = Invoice.builder().id(UUID.randomUUID()).orderId(target.getId())
                                .status("UNPAID").isPaid(false).totalAmount(new BigDecimal("100.00"))
                                .amountDue(new BigDecimal("100.00")).build();
                targetInvoice.addLine(com.restaurant.pos.invoice.domain.InvoiceLine.builder()
                                .orderLineId(own.getId()).productId(own.getProductId()).productName("Tea")
                                .quantity(BigDecimal.ONE).lineTotal(new BigDecimal("100.00")).isactive("Y").build());
                Invoice oldVoid = Invoice.builder().id(UUID.randomUUID()).orderId(target.getId())
                                .status("VOID").totalAmount(new BigDecimal("80.00")).build();
                when(invoiceRepository.findByOrderId(target.getId())).thenReturn(List.of(oldVoid, targetInvoice));

                orderService.resyncOpenInvoices(target, "Items merged from ORD-S");

                assertThat(targetInvoice.getTotalAmount()).isEqualByComparingTo("350.00");
                assertThat(targetInvoice.getAmountDue()).isEqualByComparingTo("350.00");
                assertThat(targetInvoice.getTotalTaxAmount()).isEqualByComparingTo("10.00");
                assertThat(targetInvoice.getTaxableAmount()).isEqualByComparingTo("350.00");
                assertThat(targetInvoice.getLines())
                                .extracting(com.restaurant.pos.invoice.domain.InvoiceLine::getOrderLineId)
                                .containsExactlyInAnyOrder(own.getId(), moved.getId());
                assertThat(targetInvoice.getLines()).allSatisfy(l -> assertThat(l.getInvoice()).isSameAs(targetInvoice));
                verify(invoiceRepository).save(targetInvoice);
                verify(accountingPostingService).replaceInvoiceJournal(target, targetInvoice, "Items merged from ORD-S");
                // A voided invoice is history: never touched.
                assertThat(oldVoid.getTotalAmount()).isEqualByComparingTo("80.00");
                verify(invoiceRepository, never()).save(oldVoid);
        }
}
