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
import com.restaurant.pos.common.context.CountryDefaultsRegistry;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class HardwareOrderService {

    private static final Set<String> SUPPORTED_CHECKOUT_CURRENCIES = Set.of("INR", "USD");
    private static final Set<ModuleName> FREE_BASE_MODULES = Set.of(
            ModuleName.TABLE_QR, ModuleName.MENU_IMAGES, ModuleName.ONLINE_DELIVERY
    );
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String PW_UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String PW_LOWER = "abcdefghjkmnpqrstuvwxyz";
    private static final String PW_DIGITS = "23456789";
    private static final String PW_SYMBOLS = "@#$%";
    private static final String PW_ALL = PW_UPPER + PW_LOWER + PW_DIGITS + PW_SYMBOLS;

    private final HardwareOrderRepository hardwareOrderRepository;
    private final RazorpayService razorpayService;
    private final EmailService emailService;
    private final UserRepository userRepository;
    private final ClientRepository clientRepository;
    private final OrganizationRepository organizationRepository;
    private final RoleRepository roleRepository;
    private final AuthService authService;
    private final DefaultUomService defaultUomService;
    private final DefaultCurrencyService defaultCurrencyService;
    private final PasswordEncoder passwordEncoder;
    private final MetaCapiService metaCapiService;
    private final ClientSubscriptionModuleRepository clientSubscriptionModuleRepository;

    @Value("${integrations.admin-order-emails:pnriyas50@gmail.com,cafeqrllp@gmail.com}")
    private String adminOrderEmails = "pnriyas50@gmail.com,cafeqrllp@gmail.com";

    private record PlanSpec(String planName, long inrPaise, long usdCents) {
        long amountFor(String currency) {
            return "USD".equals(currency) ? usdCents : inrPaise;
        }
    }

    private record AddonSpec(long inrPaise, long usdCents, boolean branchScoped) {
        long amountFor(String currency) {
            return "USD".equals(currency) ? usdCents : inrPaise;
        }
    }

    private static final Map<ModuleName, AddonSpec> PAID_ADDONS = Map.of(
            ModuleName.KOT, new AddonSpec(49900L, 600L, true),
            ModuleName.CREDIT_LEDGER, new AddonSpec(49900L, 600L, false),
            ModuleName.CRM, new AddonSpec(99900L, 1200L, false),
            ModuleName.BARCODE_SCANNER, new AddonSpec(99900L, 1200L, false),
            ModuleName.INVENTORY, new AddonSpec(199900L, 2400L, true)
    );

    public Map<String, Object> createPayment(CreateHardwareOrderRequest request) {
        if (request == null || isBlank(request.getPlanId())) {
            throw new BusinessException("Plan selection is required");
        }

        CustomerDetailsDto customer = request.getCustomer();
        if (customer == null || isBlank(customer.getName()) || isBlank(customer.getPhone()) || isBlank(customer.getEmail())) {
            throw new BusinessException("Customer name, phone number, and email are required");
        }

        CountryDefaultsRegistry.CountryDefaults countryDefaults = CountryDefaultsRegistry.resolve(customer.getCountry());
        String resolvedCountry = countryDefaults.isoCode();
        String checkoutCurrency = resolveCheckoutCurrency(request.getCurrency(), resolvedCountry);

        String planId = request.getPlanId().trim().toUpperCase(Locale.ROOT);
        PlanSpec planSpec = resolvePlanSpec(planId);
        List<ModuleName> selectedAddons = resolveAddonModules(request.getSelectedModules());
        long addonAmountMinorUnits = selectedAddons.stream()
                .mapToLong(m -> PAID_ADDONS.get(m).amountFor(checkoutCurrency))
                .sum();
        long amountMinorUnits = planSpec.amountFor(checkoutCurrency) + addonAmountMinorUnits;
        String selectedModulesCsv = selectedAddons.isEmpty()
                ? null
                : selectedAddons.stream().map(Enum::name).collect(Collectors.joining(","));
        String planName = planSpec.planName();

        String normalizedDialCode = resolveDialCode(customer.getDialCode(), countryDefaults);
        String normalizedPhone = normalizeE164Phone(customer.getPhone(), normalizedDialCode, countryDefaults);
        String resolvedTimezone = CountryDefaultsRegistry.resolveTimezone(customer.getTimezone(), resolvedCountry);
        String resolvedPosType = !isBlank(customer.getPosType())
                ? customer.getPosType().trim().toUpperCase(Locale.ROOT)
                : "RESTAURANT";
        String resolvedBusinessName = !isBlank(customer.getBusinessName())
                ? customer.getBusinessName().trim()
                : null;
        String normalizedEmail = customer.getEmail().trim().toLowerCase(Locale.ROOT);

        String receipt = "hwo_" + System.currentTimeMillis();
        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("type", "hardware_bundle_order");
        notes.put("plan_id", planId);
        if (selectedModulesCsv != null) {
            notes.put("selected_modules", selectedModulesCsv);
        }
        notes.put("country", resolvedCountry);
        notes.put("timezone", resolvedTimezone);
        notes.put("checkout_currency", checkoutCurrency);
        notes.put("local_currency", countryDefaults.currencyCode());
        notes.put("business_name", safe(resolvedBusinessName));
        notes.put("pos_type", resolvedPosType);
        notes.put("customer_name", customer.getName().trim());
        notes.put("customer_phone", normalizedPhone);
        notes.put("customer_email", normalizedEmail);
        notes.put("city", safe(customer.getCity()));
        notes.put("pincode", safe(customer.getPincode()));

        RazorpayOrderResponse order = razorpayService.createOrder(amountMinorUnits, checkoutCurrency, receipt, notes);

        // Pre-save order entity in PENDING status
        HardwareOrder hwOrder = HardwareOrder.builder()
                .planId(planId)
                .planName(planName)
                .selectedModules(selectedModulesCsv)
                .customerName(customer.getName().trim())
                .customerPhone(normalizedPhone)
                .customerEmail(normalizedEmail)
                .businessName(resolvedBusinessName)
                .posType(resolvedPosType)
                .country(resolvedCountry)
                .dialCode(normalizedDialCode)
                .timezone(resolvedTimezone)
                .localCurrencyCode(countryDefaults.currencyCode())
                .addressLine1(trimOrNull(customer.getAddressLine1()))
                .area(trimOrNull(customer.getArea()))
                .city(trimOrNull(customer.getCity()))
                .state(trimOrNull(customer.getState()))
                .pincode(trimOrNull(customer.getPincode()))
                .razorpayOrderId(order.getOrderId())
                .amountPaise(amountMinorUnits)
                .currency(order.getCurrency())
                .status("PENDING")
                .build();

        hardwareOrderRepository.save(hwOrder);
        log.info("Created pending hardware order {} for {} ({}, country={}, currency={})",
                order.getOrderId(), customer.getName(), planName, resolvedCountry, checkoutCurrency);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("orderId", order.getOrderId());
        response.put("keyId", order.getKeyId());
        response.put("amount", order.getAmount());
        response.put("currency", order.getCurrency());
        response.put("planName", planName);
        response.put("country", resolvedCountry);
        response.put("selectedModules", selectedAddons.stream().map(Enum::name).toList());
        return response;
    }

    @Transactional
    public Map<String, Object> verifyPayment(VerifyHardwareOrderRequest request) {
        return verifyPayment(request, null, null);
    }

    @Transactional
    public Map<String, Object> verifyPayment(VerifyHardwareOrderRequest request, String clientIp, String userAgent) {
        if (request == null || isBlank(request.getRazorpayOrderId()) || isBlank(request.getRazorpayPaymentId())) {
            throw new BusinessException("Missing payment verification details");
        }

        boolean isValid = razorpayService.verifyPaymentSignature(
                request.getRazorpayOrderId(),
                request.getRazorpayPaymentId(),
                request.getRazorpaySignature()
        );

        if (!isValid) {
            log.error("Razorpay signature verification failed for orderId: {}", request.getRazorpayOrderId());
            throw new BusinessException("Invalid payment signature");
        }

        return finalizePaidOrder(
                request.getRazorpayOrderId().trim(),
                request.getRazorpayPaymentId().trim(),
                request,
                clientIp,
                userAgent);
    }

    @Transactional
    public void handleWebhookCapture(String razorpayOrderId, String razorpayPaymentId, long amountMinorUnits, String currency) {
        if (isBlank(razorpayOrderId) || isBlank(razorpayPaymentId)) {
            return;
        }
        finalizePaidOrder(razorpayOrderId.trim(), razorpayPaymentId.trim(), null, null, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getOrderStatus(String razorpayOrderId) {
        if (isBlank(razorpayOrderId)) {
            throw new BusinessException("Order ID is required");
        }
        HardwareOrder order = hardwareOrderRepository.findByRazorpayOrderId(razorpayOrderId.trim())
                .orElseThrow(() -> new BusinessException("Order not found"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", order.getRazorpayOrderId());
        result.put("status", order.getStatus());
        result.put("provisioned", "PAID".equalsIgnoreCase(order.getStatus()) && order.getProvisionedClientId() != null);
        result.put("planId", order.getPlanId());
        result.put("planName", order.getPlanName());
        result.put("currency", order.getCurrency());
        result.put("selectedModules", parseSelectedModulesCsv(order.getSelectedModules()));
        if ("PAID".equalsIgnoreCase(order.getStatus())) {
            result.put("paymentId", order.getRazorpayPaymentId());
        }
        return result;
    }

    private Map<String, Object> finalizePaidOrder(
            String razorpayOrderId,
            String razorpayPaymentId,
            VerifyHardwareOrderRequest fallbackRequest,
            String clientIp,
            String userAgent) {

        Optional<HardwareOrder> existingByOrderOpt = hardwareOrderRepository.findByRazorpayOrderIdForUpdate(razorpayOrderId);
        Optional<HardwareOrder> existingByPaymentOpt = hardwareOrderRepository.findByRazorpayPaymentId(razorpayPaymentId);

        if (existingByPaymentOpt.isPresent() && "PAID".equalsIgnoreCase(existingByPaymentOpt.get().getStatus())) {
            log.info("Order {} payment {} already processed cleanly; skipping duplicate provisioning",
                    razorpayOrderId, razorpayPaymentId);
            return toPaymentResult(existingByPaymentOpt.get());
        }

        HardwareOrder order;
        if (existingByOrderOpt.isPresent()) {
            order = existingByOrderOpt.get();
            if ("PAID".equalsIgnoreCase(order.getStatus())) {
                log.info("Order {} already marked PAID; returning idempotent success", razorpayOrderId);
                return toPaymentResult(order);
            }
            order.setRazorpayPaymentId(razorpayPaymentId);
            order.setStatus("PAID");
        } else if (fallbackRequest != null) {
            CustomerDetailsDto c = fallbackRequest.getCustomer() != null ? fallbackRequest.getCustomer() : new CustomerDetailsDto();
            CountryDefaultsRegistry.CountryDefaults defaults = CountryDefaultsRegistry.resolve(c.getCountry());
            String dial = resolveDialCode(c.getDialCode(), defaults);
            String phone = isBlank(c.getPhone()) ? "" : normalizeE164Phone(c.getPhone(), dial, defaults);
            String planId = !isBlank(fallbackRequest.getPlanId()) ? fallbackRequest.getPlanId().trim().toUpperCase(Locale.ROOT) : "PRO";
            PlanSpec spec = resolvePlanSpec(planId);
            String fallbackCurrency = CountryDefaultsRegistry.isIndia(defaults.isoCode()) ? "INR" : "USD";

            order = HardwareOrder.builder()
                    .planId(planId)
                    .planName(spec.planName())
                    .customerName(safe(c.getName()).trim())
                    .customerPhone(phone)
                    .customerEmail(safe(c.getEmail()).trim().toLowerCase(Locale.ROOT))
                    .businessName(trimOrNull(c.getBusinessName()))
                    .posType(!isBlank(c.getPosType()) ? c.getPosType().trim().toUpperCase(Locale.ROOT) : "RESTAURANT")
                    .country(defaults.isoCode())
                    .dialCode(dial)
                    .timezone(CountryDefaultsRegistry.resolveTimezone(c.getTimezone(), defaults.isoCode()))
                    .localCurrencyCode(defaults.currencyCode())
                    .addressLine1(trimOrNull(c.getAddressLine1()))
                    .area(trimOrNull(c.getArea()))
                    .city(trimOrNull(c.getCity()))
                    .state(trimOrNull(c.getState()))
                    .pincode(trimOrNull(c.getPincode()))
                    .razorpayOrderId(razorpayOrderId)
                    .razorpayPaymentId(razorpayPaymentId)
                    .amountPaise(spec.amountFor(fallbackCurrency))
                    .currency(fallbackCurrency)
                    .status("PAID")
                    .build();
        } else {
            log.warn("Webhook capture received for unknown hardware order {} (paymentId={})", razorpayOrderId, razorpayPaymentId);
            return Map.of();
        }

        UUID provisionedClientId = provisionOrActivateAccount(order);
        if (provisionedClientId != null) {
            order.setProvisionedClientId(provisionedClientId);
            order.setProvisionedAt(LocalDateTime.now());
        }

        HardwareOrder savedOrder = hardwareOrderRepository.save(order);
        log.info("Hardware order {} successfully verified and marked PAID (clientId={})",
                savedOrder.getRazorpayOrderId(), provisionedClientId);

        notifyAdminOfNewOrder(savedOrder);
        String fbp = fallbackRequest != null ? fallbackRequest.getFbp() : null;
        String fbc = fallbackRequest != null ? fallbackRequest.getFbc() : null;
        metaCapiService.sendPurchaseAsync(savedOrder, fbp, fbc, clientIp, userAgent);
        return toPaymentResult(savedOrder);
    }

    private UUID provisionOrActivateAccount(HardwareOrder order) {
        String email = order.getCustomerEmail() != null ? order.getCustomerEmail().trim().toLowerCase(Locale.ROOT) : null;
        if (isBlank(email)) {
            log.warn("Cannot provision account for order {} - missing customer email", order.getRazorpayOrderId());
            return null;
        }

        LocalDateTime oneYearLater = LocalDateTime.now().plusYears(1);
        CountryDefaultsRegistry.CountryDefaults countryDefaults = CountryDefaultsRegistry.resolve(order.getCountry());
        String resolvedCountry = countryDefaults.isoCode();
        String resolvedTimezone = CountryDefaultsRegistry.resolveTimezone(order.getTimezone(), resolvedCountry);
        String resolvedPosType = !isBlank(order.getPosType()) ? order.getPosType().trim().toUpperCase(Locale.ROOT) : "RESTAURANT";

        Optional<User> existingUserOpt = userRepository.findByEmail(email);
        if (existingUserOpt.isPresent()) {
            User user = existingUserOpt.get();
            log.info("Existing user found for email {}. Extending active subscription by 1 year.", email);

            if (user.getClientId() != null) {
                LocalDateTime targetExpiry = oneYearLater;
                Optional<Client> existingClientOpt = clientRepository.findById(user.getClientId());
                if (existingClientOpt.isPresent()) {
                    Client client = existingClientOpt.get();
                    targetExpiry = client.getSubscriptionExpiryDate() != null && client.getSubscriptionExpiryDate().isAfter(LocalDateTime.now())
                            ? client.getSubscriptionExpiryDate().plusYears(1)
                            : oneYearLater;
                    client.setSubscriptionStatus("ACTIVE");
                    client.setSubscriptionExpiryDate(targetExpiry);
                    clientRepository.save(client);
                }

                if (user.getOrgId() != null) {
                    Optional<Organization> existingOrgOpt = organizationRepository.findById(user.getOrgId());
                    if (existingOrgOpt.isPresent()) {
                        Organization org = existingOrgOpt.get();
                        LocalDateTime base = org.getSubscriptionExpiryDate() != null && org.getSubscriptionExpiryDate().isAfter(LocalDateTime.now())
                                ? org.getSubscriptionExpiryDate().plusYears(1)
                                : oneYearLater;
                        org.setSubscriptionStatus("ACTIVE");
                        org.setSubscriptionExpiryDate(base);
                        organizationRepository.save(org);
                        targetExpiry = base;
                    }
                }

                activateSelectedModules(user.getClientId(), user.getOrgId(), order.getSelectedModules(), targetExpiry);
            }

            user.setTermsAcceptedVersion("v1.0");
            user.setTermsAcceptedAt(LocalDateTime.now());
            userRepository.save(user);

            emailService.sendWelcomeCredentialsEmail(email, order.getCustomerName(), order.getPlanName(), "[Your Existing Account Password]");
            return user.getClientId();
        } else {
            log.info("Provisioning brand new tenant & user profile for partner: {} (country={}, timezone={}, currency={})",
                    email, resolvedCountry, resolvedTimezone, countryDefaults.currencyCode());

            // 1. Create Tenant (Client)
            String clientName = !isBlank(order.getBusinessName())
                    ? order.getBusinessName().trim()
                    : (!isBlank(order.getCustomerName()) ? order.getCustomerName().trim() + "'s Restaurant" : "Cafe QR Tenant");

            Client client = Client.builder()
                    .name(clientName)
                    .ownerName(trimOrNull(order.getCustomerName()))
                    .email(email)
                    .phone(trimOrNull(order.getCustomerPhone()))
                    .address(buildAddressSummary(order))
                    .pinCode(trimOrNull(order.getPincode()))
                    .country(resolvedCountry)
                    .timezone(resolvedTimezone)
                    .currency(countryDefaults.currencyCode())
                    .posType(resolvedPosType)
                    .subscriptionStatus("ACTIVE")
                    .subscriptionExpiryDate(oneYearLater)
                    .isactive("Y")
                    .build();
            client.setCreatedBy("ONLINE_CHECKOUT");
            client = clientRepository.save(client);
            UUID clientId = client.getId();

            defaultUomService.ensureDefaultUom(clientId);

            // 2. Create Default Outlet / Org
            Organization defaultOrg = Organization.builder()
                    .name("Main Outlet")
                    .client(client)
                    .clientId(clientId)
                    .branchCode("HQ")
                    .phone(trimOrNull(order.getCustomerPhone()))
                    .address(buildAddressSummary(order))
                    .pinCode(trimOrNull(order.getPincode()))
                    .timezone(resolvedTimezone)
                    .posType(resolvedPosType)
                    .subscriptionStatus("ACTIVE")
                    .subscriptionExpiryDate(oneYearLater)
                    .isactive("Y")
                    .build();
            defaultOrg.setCreatedBy("ONLINE_CHECKOUT");
            defaultOrg = organizationRepository.save(defaultOrg);

            defaultCurrencyService.ensureDefaultCurrency(clientId, defaultOrg.getId(), resolvedCountry);
            activateSelectedModules(clientId, defaultOrg.getId(), order.getSelectedModules(), oneYearLater);

            // 3. Seed Tenant Roles
            authService.seedTenantRoles(clientId, "ONLINE_CHECKOUT");

            // 4. Create Super Admin User
            RoleEntity superAdminRole = roleRepository.findByNameAndClientId("SUPER_ADMIN", clientId)
                    .orElseGet(() -> roleRepository.findByName("SUPER_ADMIN")
                            .orElse(null));

            String rawPassword = generateSecurePassword();

            User newUser = User.builder()
                    .firstName(order.getCustomerName() != null ? order.getCustomerName() : "Partner")
                    .email(email)
                    .phone(order.getCustomerPhone())
                    .password(passwordEncoder.encode(rawPassword))
                    .roleEntity(superAdminRole)
                    .orgId(defaultOrg.getId())
                    .termsAcceptedVersion("v1.0")
                    .termsAcceptedAt(LocalDateTime.now())
                    .isactive("Y")
                    .isEnabled(true)
                    .build();
            newUser.setClientId(clientId);
            newUser.setCreatedBy("ONLINE_CHECKOUT");
            userRepository.save(newUser);

            log.info("Successfully registered & activated user: {} (User ID: {}, Client ID: {})", email, newUser.getId(), clientId);

            // Send credentials email
            emailService.sendWelcomeCredentialsEmail(email, order.getCustomerName(), order.getPlanName(), rawPassword);
            return clientId;
        }
    }

    private void notifyAdminOfNewOrder(HardwareOrder order) {
        String formattedAmount = formatOrderAmount(order.getAmountPaise(), order.getCurrency());
        String modulesLabel = isBlank(order.getSelectedModules()) ? "None (Base Only)" : order.getSelectedModules();
        String subject = "🎉 New CafeQR Order: " + order.getPlanName() + " - " + order.getCustomerName();
        String body = String.format("""
                NEW HARDWARE & SOFTWARE ORDER RECEIVED!
                ---------------------------------------
                Plan: %s
                Add-On Modules: %s
                Amount: %s
                Payment ID: %s
                Order ID: %s
                Country / Timezone / Local Currency: %s / %s / %s

                CUSTOMER DETAILS:
                Name: %s
                Business: %s (%s)
                Phone: %s
                Email: %s

                SHIPPING ADDRESS:
                %s
                %s
                %s, %s - %s (%s)

                Date: %s
                ---------------------------------------
                Please prepare any hardware shipment and reach out to the customer if needed.
                """,
                order.getPlanName(),
                modulesLabel,
                formattedAmount,
                safe(order.getRazorpayPaymentId()),
                order.getRazorpayOrderId(),
                safe(order.getCountry()),
                safe(order.getTimezone()),
                safe(order.getLocalCurrencyCode()),
                safe(order.getCustomerName()),
                !isBlank(order.getBusinessName()) ? order.getBusinessName() : "N/A",
                safe(order.getPosType()),
                safe(order.getCustomerPhone()),
                safe(order.getCustomerEmail()),
                safe(order.getAddressLine1()),
                safe(order.getArea()),
                safe(order.getCity()),
                safe(order.getState()),
                safe(order.getPincode()),
                safe(order.getCountry()),
                order.getCreatedAt() != null ? order.getCreatedAt().toString() : "Now"
        );

        String recipientsRaw = !isBlank(adminOrderEmails) ? adminOrderEmails : "pnriyas50@gmail.com,cafeqrllp@gmail.com";
        for (String rawEmail : recipientsRaw.split(",")) {
            String recipient = rawEmail.trim();
            if (recipient.isEmpty()) continue;
            try {
                log.info("Order Notification Email queued for {}", recipient);
                emailService.sendAdminOrderNotification(recipient, subject, body);
            } catch (Exception e) {
                log.warn("Could not dispatch admin order notification email to {}: {}", recipient, e.getMessage());
            }
        }
    }

    private List<ModuleName> resolveAddonModules(List<String> rawModules) {
        if (rawModules == null || rawModules.isEmpty()) {
            return List.of();
        }
        Set<ModuleName> resolved = new LinkedHashSet<>();
        for (String raw : rawModules) {
            if (isBlank(raw)) continue;
            ModuleName mod;
            try {
                mod = ModuleName.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new BusinessException("Invalid add-on module: " + raw);
            }
            if (FREE_BASE_MODULES.contains(mod)) {
                continue;
            }
            if (!PAID_ADDONS.containsKey(mod)) {
                throw new BusinessException("Unsupported add-on module: " + mod.name());
            }
            resolved.add(mod);
        }
        return new ArrayList<>(resolved);
    }

    private List<String> parseSelectedModulesCsv(String csv) {
        if (isBlank(csv)) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : csv.split(",")) {
            String t = part.trim().toUpperCase(Locale.ROOT);
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private void activateSelectedModules(UUID clientId, UUID orgId, String selectedModulesCsv, LocalDateTime expiry) {
        List<String> names = parseSelectedModulesCsv(selectedModulesCsv);
        if (clientId == null || names.isEmpty()) {
            return;
        }
        for (String name : names) {
            ModuleName mod;
            try {
                mod = ModuleName.valueOf(name);
            } catch (IllegalArgumentException ex) {
                log.warn("Skipping unknown persisted module '{}' during order provisioning", name);
                continue;
            }
            AddonSpec spec = PAID_ADDONS.get(mod);
            if (spec == null) continue;

            UUID moduleOrgId = spec.branchScoped() ? orgId : null;
            Optional<ClientSubscriptionModule> existingOpt = moduleOrgId != null
                    ? clientSubscriptionModuleRepository.findByClientIdAndOrgIdAndModuleName(clientId, moduleOrgId, mod)
                    : clientSubscriptionModuleRepository.findByClientIdAndModuleName(clientId, mod)
                            .filter(m -> m.getOrgId() == null);

            ClientSubscriptionModule entity = existingOpt.orElseGet(() -> ClientSubscriptionModule.builder()
                    .clientId(clientId)
                    .orgId(moduleOrgId)
                    .moduleName(mod)
                    .build());
            entity.setStatus("ACTIVE");
            entity.setAutoRenew(true);
            entity.setExpiryDate(expiry);
            clientSubscriptionModuleRepository.save(entity);
        }
    }

    static String generateSecurePassword() {
        char[] chars = new char[12];
        chars[0] = PW_UPPER.charAt(SECURE_RANDOM.nextInt(PW_UPPER.length()));
        chars[1] = PW_LOWER.charAt(SECURE_RANDOM.nextInt(PW_LOWER.length()));
        chars[2] = PW_DIGITS.charAt(SECURE_RANDOM.nextInt(PW_DIGITS.length()));
        chars[3] = PW_SYMBOLS.charAt(SECURE_RANDOM.nextInt(PW_SYMBOLS.length()));
        for (int i = 4; i < chars.length; i++) {
            chars[i] = PW_ALL.charAt(SECURE_RANDOM.nextInt(PW_ALL.length()));
        }
        for (int i = chars.length - 1; i > 0; i--) {
            int j = SECURE_RANDOM.nextInt(i + 1);
            char tmp = chars[i];
            chars[i] = chars[j];
            chars[j] = tmp;
        }
        return new String(chars);
    }

    private PlanSpec resolvePlanSpec(String planId) {
        return switch (planId) {
            case "STARTER" -> new PlanSpec("Starter Kit (2-inch Bluetooth Printer + 1 Year POS)", 499900L, 5900L);
            case "PRO" -> new PlanSpec("Pro Kit (3-inch Bluetooth Printer + 1 Year POS)", 799900L, 9500L);
            case "SOFTWARE_ONLY" -> new PlanSpec("CafeQR POS Software Only (1 Year)", 249900L, 3200L);
            default -> throw new BusinessException("Invalid plan selected: " + planId);
        };
    }

    private String resolveCheckoutCurrency(String requestedCurrency, String resolvedCountry) {
        boolean india = CountryDefaultsRegistry.isIndia(resolvedCountry);
        if (isBlank(requestedCurrency)) {
            return india ? "INR" : "USD";
        }
        String upper = requestedCurrency.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_CHECKOUT_CURRENCIES.contains(upper)) {
            throw new BusinessException("Unsupported payment currency: " + requestedCurrency);
        }
        if (india) {
            return "INR";
        }
        return upper;
    }

    private String resolveDialCode(String rawDialCode, CountryDefaultsRegistry.CountryDefaults defaults) {
        if (!isBlank(rawDialCode)) {
            String digits = rawDialCode.replaceAll("[^0-9]", "");
            if (!digits.isEmpty()) {
                return "+" + digits;
            }
        }
        return defaults.dialCode();
    }

    static String normalizeE164Phone(String rawPhone, String dialCode, CountryDefaultsRegistry.CountryDefaults defaults) {
        if (rawPhone == null || rawPhone.isBlank()) {
            throw new BusinessException("Phone number is required");
        }
        String trimmed = rawPhone.trim();
        String digits = trimmed.replaceAll("[^0-9]", "");
        if (digits.length() < 7 || digits.length() > 15) {
            throw new BusinessException("Enter a valid phone number with 7 to 15 digits");
        }
        if (trimmed.startsWith("+")) {
            return "+" + digits;
        }

        String dialDigits = dialCode != null ? dialCode.replaceAll("[^0-9]", "") : "";
        boolean isIndiaDefault = CountryDefaultsRegistry.INDIA.isoCode().equalsIgnoreCase(defaults.isoCode());
        boolean alreadyHasDial = !dialDigits.isEmpty()
                && digits.startsWith(dialDigits)
                && (digits.length() - dialDigits.length() >= 7)
                && !(isIndiaDefault && digits.length() == 10);

        String combinedDigits = (alreadyHasDial || dialDigits.isEmpty()) ? digits : (dialDigits + digits);
        if (combinedDigits.length() > 15) {
            throw new BusinessException("Enter a valid phone number");
        }
        return "+" + combinedDigits;
    }

    private Map<String, Object> toPaymentResult(HardwareOrder savedOrder) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", savedOrder.getRazorpayOrderId());
        result.put("paymentId", savedOrder.getRazorpayPaymentId());
        result.put("status", savedOrder.getStatus());
        result.put("planName", savedOrder.getPlanName());
        result.put("currency", savedOrder.getCurrency());
        result.put("country", savedOrder.getCountry());
        result.put("email", savedOrder.getCustomerEmail());
        return result;
    }

    private String formatOrderAmount(long amountMinorUnits, String currency) {
        String curr = !isBlank(currency) ? currency.trim().toUpperCase(Locale.ROOT) : "INR";
        if ("USD".equals(curr)) {
            return String.format(Locale.US, "$%.2f USD", amountMinorUnits / 100.0);
        }
        return String.format(Locale.US, "Rs %.2f %s", amountMinorUnits / 100.0, curr);
    }

    private String buildAddressSummary(HardwareOrder order) {
        StringBuilder sb = new StringBuilder();
        for (String part : new String[]{order.getAddressLine1(), order.getArea(), order.getCity(), order.getState(), order.getPincode(), order.getCountry()}) {
            if (!isBlank(part)) {
                if (!sb.isEmpty()) {
                    sb.append(", ");
                }
                sb.append(part.trim());
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private String trimOrNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String safe(String s) {
        return s != null ? s : "";
    }
}
