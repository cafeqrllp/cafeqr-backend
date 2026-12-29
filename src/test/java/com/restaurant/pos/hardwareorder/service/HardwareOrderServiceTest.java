package com.restaurant.pos.hardwareorder.service;

import com.restaurant.pos.auth.domain.RoleEntity;
import com.restaurant.pos.auth.domain.User;
import com.restaurant.pos.auth.repository.RoleRepository;
import com.restaurant.pos.auth.repository.UserRepository;
import com.restaurant.pos.auth.service.AuthService;
import com.restaurant.pos.auth.service.EmailService;
import com.restaurant.pos.client.domain.Client;
import com.restaurant.pos.client.domain.Organization;
import com.restaurant.pos.client.repository.ClientRepository;
import com.restaurant.pos.client.repository.OrganizationRepository;
import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.hardwareorder.domain.HardwareOrder;
import com.restaurant.pos.hardwareorder.dto.CreateHardwareOrderRequest;
import com.restaurant.pos.hardwareorder.dto.CustomerDetailsDto;
import com.restaurant.pos.hardwareorder.dto.VerifyHardwareOrderRequest;
import com.restaurant.pos.hardwareorder.repository.HardwareOrderRepository;
import com.restaurant.pos.payment.dto.RazorpayOrderResponse;
import com.restaurant.pos.payment.service.MetaCapiService;
import com.restaurant.pos.payment.service.RazorpayService;
import com.restaurant.pos.product.service.DefaultUomService;
import com.restaurant.pos.purchasing.service.DefaultCurrencyService;
import com.restaurant.pos.subscription.domain.ClientSubscriptionModule;
import com.restaurant.pos.subscription.domain.ModuleName;
import com.restaurant.pos.subscription.repository.ClientSubscriptionModuleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HardwareOrderServiceTest {

    private HardwareOrderRepository hardwareOrderRepository;
    private RazorpayService razorpayService;
    private EmailService emailService;
    private UserRepository userRepository;
    private ClientRepository clientRepository;
    private OrganizationRepository organizationRepository;
    private RoleRepository roleRepository;
    private AuthService authService;
    private DefaultUomService defaultUomService;
    private DefaultCurrencyService defaultCurrencyService;
    private PasswordEncoder passwordEncoder;
    private MetaCapiService metaCapiService;
    private ClientSubscriptionModuleRepository clientSubscriptionModuleRepository;
    private HardwareOrderService service;

    @BeforeEach
    void setUp() {
        hardwareOrderRepository = mock(HardwareOrderRepository.class);
        razorpayService = mock(RazorpayService.class);
        emailService = mock(EmailService.class);
        userRepository = mock(UserRepository.class);
        clientRepository = mock(ClientRepository.class);
        organizationRepository = mock(OrganizationRepository.class);
        roleRepository = mock(RoleRepository.class);
        authService = mock(AuthService.class);
        defaultUomService = mock(DefaultUomService.class);
        defaultCurrencyService = mock(DefaultCurrencyService.class);
        passwordEncoder = mock(PasswordEncoder.class);
        metaCapiService = mock(MetaCapiService.class);
        clientSubscriptionModuleRepository = mock(ClientSubscriptionModuleRepository.class);

        when(passwordEncoder.encode(anyString())).thenReturn("encoded-pw");
        when(hardwareOrderRepository.save(any(HardwareOrder.class))).thenAnswer(inv -> inv.getArgument(0));
        when(clientSubscriptionModuleRepository.save(any(ClientSubscriptionModule.class))).thenAnswer(inv -> inv.getArgument(0));

        service = new HardwareOrderService(
                hardwareOrderRepository,
                razorpayService,
                emailService,
                userRepository,
                clientRepository,
                organizationRepository,
                roleRepository,
                authService,
                defaultUomService,
                defaultCurrencyService,
                passwordEncoder,
                metaCapiService,
                clientSubscriptionModuleRepository
        );
    }

    @Test
    void createPayment_maldivesCustomerUsesUsdAndE164Phone() {
        when(razorpayService.createOrder(eq(3200L), eq("USD"), anyString(), anyMap()))
                .thenReturn(RazorpayOrderResponse.builder()
                        .orderId("order_mv_1")
                        .amount(3200L)
                        .currency("USD")
                        .keyId("rzp_test_123")
                        .build());

        CreateHardwareOrderRequest req = CreateHardwareOrderRequest.builder()
                .planId("SOFTWARE_ONLY")
                .currency("USD")
                .customer(CustomerDetailsDto.builder()
                        .name("Ahmed Waheed")
                        .businessName("Canvas Cafe")
                        .posType("CAFE")
                        .phone("733-2764")
                        .email("CanvasCafe2@gmail.com")
                        .country("MV")
                        .dialCode("+960")
                        .timezone("Indian/Maldives")
                        .build())
                .build();

        Map<String, Object> res = service.createPayment(req);

        assertThat(res.get("orderId")).isEqualTo("order_mv_1");
        assertThat(res.get("amount")).isEqualTo(3200L);
        assertThat(res.get("currency")).isEqualTo("USD");

        ArgumentCaptor<HardwareOrder> orderCaptor = ArgumentCaptor.forClass(HardwareOrder.class);
        verify(hardwareOrderRepository).save(orderCaptor.capture());
        HardwareOrder saved = orderCaptor.getValue();
        assertThat(saved.getCustomerPhone()).isEqualTo("+9607332764");
        assertThat(saved.getCountry()).isEqualTo("MV");
        assertThat(saved.getTimezone()).isEqualTo("Indian/Maldives");
        assertThat(saved.getLocalCurrencyCode()).isEqualTo("MVR");
        assertThat(saved.getBusinessName()).isEqualTo("Canvas Cafe");
    }

    @Test
    void createPayment_indiaPhoneStartingWith91AndEnforcesInr() {
        when(razorpayService.createOrder(eq(499900L), eq("INR"), anyString(), anyMap()))
                .thenReturn(RazorpayOrderResponse.builder()
                        .orderId("order_in_1")
                        .amount(499900L)
                        .currency("INR")
                        .keyId("rzp_test_123")
                        .build());

        CreateHardwareOrderRequest req = CreateHardwareOrderRequest.builder()
                .planId("STARTER")
                .currency("USD") // spoofed; must stay INR for India
                .customer(CustomerDetailsDto.builder()
                        .name("Riyas")
                        .businessName("Spice Hub")
                        .phone("9123456789")
                        .email("riyas@example.com")
                        .country("IN")
                        .build())
                .build();

        Map<String, Object> res = service.createPayment(req);
        assertThat(res.get("currency")).isEqualTo("INR");

        ArgumentCaptor<HardwareOrder> orderCaptor = ArgumentCaptor.forClass(HardwareOrder.class);
        verify(hardwareOrderRepository).save(orderCaptor.capture());
        assertThat(orderCaptor.getValue().getCustomerPhone()).isEqualTo("+919123456789");
    }

    @Test
    void verifyPayment_provisionsInternationalTenantWithCurrencyAndPreventsDoubleReplay() {
        HardwareOrder pending = HardwareOrder.builder()
                .id(UUID.randomUUID())
                .planId("SOFTWARE_ONLY")
                .planName("CafeQR POS Software Only (1 Year)")
                .customerName("Ahmed Waheed")
                .customerPhone("+9607332764")
                .customerEmail("canvascafe2@gmail.com")
                .businessName("Canvas Cafe")
                .posType("CAFE")
                .country("MV")
                .timezone("Indian/Maldives")
                .localCurrencyCode("MVR")
                .razorpayOrderId("order_mv_1")
                .amountPaise(3200L)
                .currency("USD")
                .status("PENDING")
                .build();

        when(razorpayService.verifyPaymentSignature("order_mv_1", "pay_mv_1", "sig_1")).thenReturn(true);
        when(hardwareOrderRepository.findByRazorpayOrderIdForUpdate("order_mv_1")).thenReturn(Optional.of(pending));
        when(hardwareOrderRepository.findByRazorpayPaymentId("pay_mv_1")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("canvascafe2@gmail.com")).thenReturn(Optional.empty());

        UUID clientId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        when(clientRepository.save(any(Client.class))).thenAnswer(inv -> {
            Client c = inv.getArgument(0);
            c.setId(clientId);
            return c;
        });
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> {
            Organization o = inv.getArgument(0);
            o.setId(orgId);
            return o;
        });
        when(roleRepository.findByNameAndClientId("SUPER_ADMIN", clientId))
                .thenReturn(Optional.of(RoleEntity.builder().name("SUPER_ADMIN").build()));

        VerifyHardwareOrderRequest verifyReq = VerifyHardwareOrderRequest.builder()
                .razorpayOrderId("order_mv_1")
                .razorpayPaymentId("pay_mv_1")
                .razorpaySignature("sig_1")
                .build();

        Map<String, Object> result = service.verifyPayment(verifyReq);
        assertThat(result.get("status")).isEqualTo("PAID");
        assertThat(pending.getProvisionedClientId()).isEqualTo(clientId);

        ArgumentCaptor<Client> clientCaptor = ArgumentCaptor.forClass(Client.class);
        verify(clientRepository).save(clientCaptor.capture());
        assertThat(clientCaptor.getValue().getCountry()).isEqualTo("MV");
        assertThat(clientCaptor.getValue().getTimezone()).isEqualTo("Indian/Maldives");
        assertThat(clientCaptor.getValue().getCurrency()).isEqualTo("MVR");
        assertThat(clientCaptor.getValue().getName()).isEqualTo("Canvas Cafe");

        verify(defaultUomService).ensureDefaultUom(clientId);
        verify(defaultCurrencyService).ensureDefaultCurrency(clientId, orgId, "MV");
        verify(authService).seedTenantRoles(clientId, "ONLINE_CHECKOUT");
        ArgumentCaptor<String> passwordCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendWelcomeCredentialsEmail(eq("canvascafe2@gmail.com"), eq("Ahmed Waheed"), anyString(), passwordCaptor.capture());
        assertThat(passwordCaptor.getValue())
                .hasSize(12)
                .isNotEqualTo("CafeQR@2764")
                .doesNotContain("2764");
        verify(emailService).sendAdminOrderNotification(eq("pnriyas50@gmail.com"), anyString(), anyString());
        verify(emailService).sendAdminOrderNotification(eq("cafeqrllp@gmail.com"), anyString(), anyString());

        when(hardwareOrderRepository.findByRazorpayPaymentId("pay_mv_1")).thenReturn(Optional.of(pending));
        service.handleWebhookCapture("order_mv_1", "pay_mv_1", 3200L, "USD");
        verify(clientRepository, times(1)).save(any(Client.class));
        verify(emailService, times(1)).sendWelcomeCredentialsEmail(any(), any(), any(), any());
    }

    @Test
    void getOrderStatus_omitsPiiFields() {
        HardwareOrder order = HardwareOrder.builder()
                .razorpayOrderId("order_1")
                .razorpayPaymentId("pay_1")
                .status("PAID")
                .planId("SOFTWARE_ONLY")
                .planName("CafeQR POS Software Only (1 Year)")
                .currency("USD")
                .customerEmail("secret@example.com")
                .customerPhone("+9607332764")
                .provisionedClientId(UUID.randomUUID())
                .build();
        when(hardwareOrderRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(order));

        Map<String, Object> status = service.getOrderStatus("order_1");
        assertThat(status.get("status")).isEqualTo("PAID");
        assertThat(status.get("provisioned")).isEqualTo(true);
        assertThat(status).doesNotContainKeys("email", "customerEmail", "phone", "customerPhone");
    }

    @Test
    void createPayment_withSelectedModules_deduplicatesAndComputesServerTotals() {
        when(razorpayService.createOrder(eq(499700L), eq("INR"), anyString(), anyMap()))
                .thenReturn(RazorpayOrderResponse.builder()
                        .orderId("order_in_addons")
                        .amount(499700L)
                        .currency("INR")
                        .keyId("rzp_test_123")
                        .build());

        CreateHardwareOrderRequest inrReq = CreateHardwareOrderRequest.builder()
                .planId("SOFTWARE_ONLY")
                .currency("INR")
                .selectedModules(List.of("KOT", "INVENTORY", "kot", "TABLE_QR"))
                .customer(CustomerDetailsDto.builder()
                        .name("Riyas")
                        .phone("9876543210")
                        .email("riyas@example.com")
                        .country("IN")
                        .build())
                .build();

        Map<String, Object> inrRes = service.createPayment(inrReq);
        assertThat(inrRes.get("amount")).isEqualTo(499700L);
        assertThat(inrRes.get("selectedModules")).isEqualTo(List.of("KOT", "INVENTORY"));

        when(razorpayService.createOrder(eq(6200L), eq("USD"), anyString(), anyMap()))
                .thenReturn(RazorpayOrderResponse.builder()
                        .orderId("order_usd_addons")
                        .amount(6200L)
                        .currency("USD")
                        .keyId("rzp_test_123")
                        .build());

        CreateHardwareOrderRequest usdReq = CreateHardwareOrderRequest.builder()
                .planId("SOFTWARE_ONLY")
                .currency("USD")
                .selectedModules(List.of("KOT", "INVENTORY"))
                .customer(CustomerDetailsDto.builder()
                        .name("Alex")
                        .phone("5551234567")
                        .email("alex@example.com")
                        .country("US")
                        .dialCode("+1")
                        .build())
                .build();

        Map<String, Object> usdRes = service.createPayment(usdReq);
        assertThat(usdRes.get("amount")).isEqualTo(6200L);
        assertThat(usdRes.get("currency")).isEqualTo("USD");
    }

    @Test
    void createPayment_withInvalidModule_throwsBusinessException() {
        CreateHardwareOrderRequest req = CreateHardwareOrderRequest.builder()
                .planId("SOFTWARE_ONLY")
                .selectedModules(List.of("FAKE_MODULE"))
                .customer(CustomerDetailsDto.builder()
                        .name("Riyas")
                        .phone("9876543210")
                        .email("riyas@example.com")
                        .country("IN")
                        .build())
                .build();

        assertThatThrownBy(() -> service.createPayment(req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Invalid add-on module");
    }

    @Test
    void verifyPayment_provisionsSelectedModulesWithCorrectScope() {
        HardwareOrder pending = HardwareOrder.builder()
                .id(UUID.randomUUID())
                .planId("SOFTWARE_ONLY")
                .planName("CafeQR POS Software Only (1 Year)")
                .selectedModules("KOT,CREDIT_LEDGER,INVENTORY")
                .customerName("Neha")
                .customerPhone("+919876543210")
                .customerEmail("neha@example.com")
                .businessName("Brew House")
                .country("IN")
                .timezone("Asia/Kolkata")
                .localCurrencyCode("INR")
                .razorpayOrderId("order_mod_1")
                .amountPaise(549600L)
                .currency("INR")
                .status("PENDING")
                .build();

        when(razorpayService.verifyPaymentSignature("order_mod_1", "pay_mod_1", "sig_mod")).thenReturn(true);
        when(hardwareOrderRepository.findByRazorpayOrderIdForUpdate("order_mod_1")).thenReturn(Optional.of(pending));
        when(hardwareOrderRepository.findByRazorpayPaymentId("pay_mod_1")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("neha@example.com")).thenReturn(Optional.empty());

        UUID clientId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        when(clientRepository.save(any(Client.class))).thenAnswer(inv -> {
            Client c = inv.getArgument(0);
            c.setId(clientId);
            return c;
        });
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> {
            Organization o = inv.getArgument(0);
            o.setId(orgId);
            return o;
        });
        when(clientSubscriptionModuleRepository.findByClientIdAndOrgIdAndModuleName(any(), any(), any()))
                .thenReturn(Optional.empty());
        when(clientSubscriptionModuleRepository.findByClientIdAndModuleName(any(), any()))
                .thenReturn(Optional.empty());

        service.verifyPayment(VerifyHardwareOrderRequest.builder()
                .razorpayOrderId("order_mod_1")
                .razorpayPaymentId("pay_mod_1")
                .razorpaySignature("sig_mod")
                .build());

        ArgumentCaptor<ClientSubscriptionModule> modCaptor = ArgumentCaptor.forClass(ClientSubscriptionModule.class);
        verify(clientSubscriptionModuleRepository, times(3)).save(modCaptor.capture());
        List<ClientSubscriptionModule> savedMods = modCaptor.getAllValues();

        assertThat(savedMods).anyMatch(m -> m.getModuleName() == ModuleName.KOT && orgId.equals(m.getOrgId()) && "ACTIVE".equals(m.getStatus()));
        assertThat(savedMods).anyMatch(m -> m.getModuleName() == ModuleName.INVENTORY && orgId.equals(m.getOrgId()) && "ACTIVE".equals(m.getStatus()));
        assertThat(savedMods).anyMatch(m -> m.getModuleName() == ModuleName.CREDIT_LEDGER && m.getOrgId() == null && "ACTIVE".equals(m.getStatus()));
    }

    @Test
    void generateSecurePassword_isRandomAndMeetsComplexity() {
        String p1 = HardwareOrderService.generateSecurePassword();
        String p2 = HardwareOrderService.generateSecurePassword();
        assertThat(p1).hasSize(12).matches(".*[A-Z].*").matches(".*[a-z].*").matches(".*[0-9].*").matches(".*[@#$%].*");
        assertThat(p2).hasSize(12).isNotEqualTo(p1);
    }
}
