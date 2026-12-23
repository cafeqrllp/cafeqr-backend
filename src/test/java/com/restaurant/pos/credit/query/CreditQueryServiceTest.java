package com.restaurant.pos.credit.query;

import com.restaurant.pos.accounting.repository.PaymentAllocationRepository;
import com.restaurant.pos.common.context.TimezoneResolver;
import com.restaurant.pos.common.service.CurrencyScaleService;
import com.restaurant.pos.credit.common.CreditGuard;
import com.restaurant.pos.credit.domain.CreditCustomer;
import com.restaurant.pos.credit.dto.CreditBPartnerDto;
import com.restaurant.pos.credit.repository.CreditCustomerRepository;
import com.restaurant.pos.invoice.repository.InvoiceRepository;
import com.restaurant.pos.order.domain.PaymentType;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.order.repository.PaymentRepository;
import com.restaurant.pos.purchasing.domain.Vendor;
import com.restaurant.pos.purchasing.repository.VendorRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CreditQueryServiceTest {

    private CreditGuard creditGuard;
    private CreditCustomerRepository creditCustomerRepository;
    private VendorRepository vendorRepository;
    private InvoiceRepository invoiceRepository;
    private PaymentRepository paymentRepository;
    private PaymentAllocationRepository paymentAllocationRepository;
    private OrderRepository orderRepository;
    private TimezoneResolver timezoneResolver;
    private CurrencyScaleService currencyScale;

    private CreditQueryService service;

    private final UUID clientId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        creditGuard = mock(CreditGuard.class);
        creditCustomerRepository = mock(CreditCustomerRepository.class);
        vendorRepository = mock(VendorRepository.class);
        invoiceRepository = mock(InvoiceRepository.class);
        paymentRepository = mock(PaymentRepository.class);
        paymentAllocationRepository = mock(PaymentAllocationRepository.class);
        orderRepository = mock(OrderRepository.class);
        timezoneResolver = mock(TimezoneResolver.class);
        currencyScale = mock(CurrencyScaleService.class);

        when(currencyScale.decimalPlaces(any(), any())).thenReturn(2);
        when(creditGuard.requireClient()).thenReturn(clientId);
        when(creditGuard.money(nullable(BigDecimal.class), anyInt())).thenAnswer(invocation -> {
            BigDecimal val = invocation.getArgument(0);
            int scale = invocation.getArgument(1);
            return (val == null ? BigDecimal.ZERO : val).setScale(scale, RoundingMode.HALF_UP);
        });

        service = new CreditQueryService(
                creditGuard,
                creditCustomerRepository,
                vendorRepository,
                invoiceRepository,
                paymentRepository,
                paymentAllocationRepository,
                orderRepository,
                timezoneResolver,
                currencyScale
        );
    }

    @Test
    void listCustomersSubtractsUnallocatedInboundAllocationsAndAllowsNegative() {
        UUID pranavId = UUID.randomUUID();
        UUID advanceId = UUID.randomUUID();
        UUID unpaidOnlyId = UUID.randomUUID();

        CreditCustomer pranav = CreditCustomer.builder()
                .id(pranavId)
                .name("Dr Pranav")
                .status("ACTIVE")
                .openingBalance(new BigDecimal("16210.00"))
                .build();
        pranav.setClientId(clientId);

        CreditCustomer advance = CreditCustomer.builder()
                .id(advanceId)
                .name("Advance Customer")
                .status("ACTIVE")
                .openingBalance(new BigDecimal("5000.00"))
                .build();
        advance.setClientId(clientId);

        CreditCustomer unpaidOnly = CreditCustomer.builder()
                .id(unpaidOnlyId)
                .name("No Payment Customer")
                .status("ACTIVE")
                .openingBalance(new BigDecimal("3060.00"))
                .build();
        unpaidOnly.setClientId(clientId);

        List<UUID> ids = List.of(pranavId, advanceId, unpaidOnlyId);
        when(creditCustomerRepository.findByClientIdAndIsactiveOrderByNameAsc(clientId, "Y"))
                .thenReturn(List.of(pranav, advance, unpaidOnly));
        when(invoiceRepository.sumTotalAmountByCustomerIds(clientId, null, ids)).thenReturn(Collections.emptyList());
        when(invoiceRepository.sumAmountDueByCustomerIds(clientId, null, ids)).thenReturn(Collections.emptyList());
        when(paymentRepository.sumPaidByCustomerIds(clientId, null, ids)).thenReturn(List.of(
                new Object[]{pranavId, new BigDecimal("10000.00")},
                new Object[]{advanceId, new BigDecimal("7000.00")}
        ));
        when(paymentAllocationRepository.sumUnallocatedByPartnerIds(clientId, null, ids, PaymentType.INBOUND))
                .thenReturn(List.of(
                        new Object[]{pranavId, new BigDecimal("10000.00")},
                        new Object[]{advanceId, new BigDecimal("7000.00")}
                ));
        when(invoiceRepository.countOpenInvoicesByCustomerIds(clientId, null, ids)).thenReturn(Collections.emptyList());

        List<CreditBPartnerDto> result = service.listPartners(null, "CUSTOMER");

        assertThat(result).hasSize(3);
        assertThat(result.get(0).getBalance()).isEqualByComparingTo("6210.00");
        assertThat(result.get(0).getTotalCreditExtended()).isEqualByComparingTo("16210.00");
        assertThat(result.get(1).getBalance()).isEqualByComparingTo("-2000.00");
        assertThat(result.get(2).getBalance()).isEqualByComparingTo("3060.00");
    }

    @Test
    void listVendorsSubtractsUnallocatedOutboundAllocations() {
        UUID vendorId = UUID.randomUUID();
        Vendor vendor = Vendor.builder()
                .id(vendorId)
                .name("Dairy Supplier")
                .openingBalance(new BigDecimal("10000.00"))
                .isactive("Y")
                .build();
        vendor.setClientId(clientId);

        List<UUID> ids = List.of(vendorId);
        when(creditGuard.isVendor("VENDOR")).thenReturn(true);
        when(vendorRepository.findByClientIdOrderByNameAsc(clientId)).thenReturn(List.of(vendor));
        when(invoiceRepository.sumTotalAmountByVendorIds(clientId, null, ids)).thenReturn(Collections.emptyList());
        when(invoiceRepository.sumAmountDueByVendorIds(clientId, null, ids)).thenReturn(Collections.emptyList());
        when(paymentRepository.sumPaidByVendorIds(clientId, null, ids))
                .thenReturn(Collections.<Object[]>singletonList(new Object[]{vendorId, new BigDecimal("4000.00")}));
        when(paymentAllocationRepository.sumUnallocatedByPartnerIds(clientId, null, ids, PaymentType.OUTBOUND))
                .thenReturn(Collections.<Object[]>singletonList(new Object[]{vendorId, new BigDecimal("4000.00")}));
        when(invoiceRepository.countOpenInvoicesByVendorIds(clientId, null, ids)).thenReturn(Collections.emptyList());

        List<CreditBPartnerDto> result = service.listPartners(null, "VENDOR");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getBalance()).isEqualByComparingTo("6000.00");
        assertThat(result.get(0).getTotalCreditExtended()).isEqualByComparingTo("10000.00");
    }
}
