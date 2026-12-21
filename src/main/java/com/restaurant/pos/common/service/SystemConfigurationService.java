package com.restaurant.pos.common.service;

import com.restaurant.pos.common.dto.ConfigurationDto;
import com.restaurant.pos.common.entity.SystemConfiguration;
import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.repository.SystemConfigurationRepository;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.common.tenant.UserContext;
import com.restaurant.pos.common.util.SecurityUtils;
import com.restaurant.pos.client.domain.Client;
import com.restaurant.pos.client.repository.ClientRepository;
import com.restaurant.pos.client.repository.OrganizationRepository;
import com.restaurant.pos.purchasing.repository.CurrencyRepository;
import com.restaurant.pos.subscription.domain.ModuleName;
import com.restaurant.pos.subscription.domain.ClientSubscriptionModule;
import com.restaurant.pos.subscription.repository.ClientSubscriptionModuleRepository;
import com.restaurant.pos.pos.sale.query.PosCacheInvalidationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.Collections;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class SystemConfigurationService {

    /**
     * Settings > Enable MCP (Ask CafeQR) is not released yet: it is always reported and saved as off,
     * so no AI tokens can be issued. Set to true when the feature goes live.
     */
    static final boolean MCP_AVAILABLE = false;

    private final SystemConfigurationRepository repository;
    private final ObjectMapper objectMapper;
    private final ClientRepository clientRepository;
    private final OrganizationRepository organizationRepository;
    private final CurrencyRepository currencyRepository;
    private final ClientSubscriptionModuleRepository clientSubscriptionModuleRepository;

    @Autowired(required = false)
    @Lazy
    private PosCacheInvalidationService posCacheInvalidationService;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ConfigurationDto getConfiguration() {
        UUID clientId = TenantContext.getCurrentTenant();
        if (clientId == null) {
            return mapToDto(getGlobalConfiguration());
        }
        // Branch-aware resolution: try branch config first, then client default
        UUID orgId = SecurityUtils.isSuperAdmin()
                ? TenantContext.getCurrentOrg()
                : UserContext.getContext().getOrgId();
        SystemConfiguration config = resolveConfiguration(clientId, orgId);
        return mapToDto(config);
    }

    @Transactional
    public ConfigurationDto updateConfiguration(ConfigurationDto dto) {
        UUID clientId = TenantContext.getCurrentTenant();
        if (clientId == null) {
            throw new BusinessException("Client context is required to update system configuration");
        }

        UUID orgId = SecurityUtils.isSuperAdmin()
                ? TenantContext.getCurrentOrg()
                : UserContext.getContext().getOrgId();
        if (orgId != null) {
            return updateBranchConfiguration(orgId, dto);
        }

        validateModuleSubscriptions(clientId, null, dto);

        SystemConfiguration config = getOrCreateTenantConfiguration(clientId);

        updateEntityFromDto(config, dto);
        SystemConfiguration saved = repository.save(config);
        invalidatePosCaches(clientId, orgId);
        log.info("System configuration updated successfully. clientId={}", clientId);
        return mapToDto(saved);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ConfigurationDto getConfigurationForClientAndBranch(UUID clientId, UUID orgId) {
        if (clientId == null) {
            return mapToDto(getGlobalConfiguration());
        }
        SystemConfiguration config = resolveConfiguration(clientId, orgId);
        return mapToDto(config);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ConfigurationDto getConfigurationForClient(UUID clientId) {
        SystemConfiguration config = clientId == null
                ? getGlobalConfiguration()
                : getOrCreateTenantConfiguration(clientId);
        return mapToDto(config);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // BRANCH-LEVEL CONFIG OVERRIDES
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Get configuration for a specific branch.
     * Returns the branch-level override if it exists, otherwise the client default.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ConfigurationDto getConfigurationForBranch(UUID orgId) {
        UUID clientId = TenantContext.getCurrentTenant();
        if (clientId == null) {
            throw new BusinessException("Client context is required");
        }
        SystemConfiguration config = resolveConfiguration(clientId, orgId);
        ConfigurationDto dto = mapToDto(config);
        dto.setBranchOverride(config.getOrgId() != null);
        return dto;
    }

    /**
     * Returns the effective (resolved) configuration that a branch actually uses at
     * runtime.
     * Branch override is merged on top of client default — identical to what POS
     * uses.
     * Also sets branchOverride=true if a custom override row exists.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ConfigurationDto getEffectiveConfigurationForBranch(UUID orgId) {
        UUID clientId = TenantContext.getCurrentTenant();
        if (clientId == null) {
            throw new BusinessException("Client context is required");
        }
        // Check if a branch-specific row exists
        boolean hasBranchOverride = repository.findFirstByClientIdAndOrgId(clientId, orgId).isPresent();
        // resolveConfiguration already falls back to client default if no branch row
        SystemConfiguration effective = resolveConfiguration(clientId, orgId);
        ConfigurationDto dto = mapToDto(effective);
        dto.setBranchOverride(hasBranchOverride);
        return dto;
    }

    /**
     * Save a branch-level configuration override (full copy strategy).
     * Creates a new branch config row if none exists, copying from the client
     * default first.
     */
    @Transactional
    public ConfigurationDto updateBranchConfiguration(UUID orgId, ConfigurationDto dto) {
        UUID clientId = TenantContext.getCurrentTenant();
        if (clientId == null) {
            throw new BusinessException("Client context is required");
        }
        if (orgId == null) {
            throw new BusinessException("Branch ID is required for branch-level configuration");
        }

        validateModuleSubscriptions(clientId, orgId, dto);

        SystemConfiguration branchConfig = repository.findFirstByClientIdAndOrgId(clientId, orgId)
                .orElseGet(() -> {
                    // Full-copy strategy: clone the client default into a new branch row
                    SystemConfiguration clientDefault = getOrCreateTenantConfiguration(clientId);
                    SystemConfiguration copy = cloneConfiguration(clientDefault);
                    copy.setId(null);
                    copy.setOrgId(orgId);
                    return copy;
                });

        updateEntityFromDto(branchConfig, dto);
        SystemConfiguration saved = repository.save(branchConfig);
        invalidatePosCaches(clientId, orgId);
        log.info("Branch configuration updated. clientId={}, orgId={}", clientId, orgId);
        ConfigurationDto result = mapToDto(saved);
        result.setBranchOverride(true);
        return result;
    }

    /**
     * Delete the branch-level override, reverting the branch to the client default.
     */
    @Transactional
    public void deleteBranchConfiguration(UUID orgId) {
        UUID clientId = TenantContext.getCurrentTenant();
        if (clientId == null) {
            throw new BusinessException("Client context is required");
        }
        if (orgId == null) {
            throw new BusinessException("Branch ID is required");
        }
        repository.deleteByClientIdAndOrgId(clientId, orgId);
        invalidatePosCaches(clientId, orgId);
        log.info("Branch configuration override deleted (reverted to client default). clientId={}, orgId={}", clientId,
                orgId);
    }

    private void invalidatePosCaches(UUID clientId, UUID orgId) {
        if (posCacheInvalidationService != null) {
            try {
                posCacheInvalidationService.invalidateConfiguration(clientId, orgId);
                posCacheInvalidationService.invalidateProducts(clientId, orgId);
                // category tab order depends on categorySortMode
                posCacheInvalidationService.invalidateCategories(clientId, orgId);
            } catch (Exception ex) {
                log.warn("Failed to invalidate POS caches for clientId={}, orgId={}: {}", clientId, orgId, ex.getMessage());
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // RESOLUTION LOGIC
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Resolution order:
     * 1. Branch-level config (client_id + org_id) — if exists
     * 2. Client-level config (client_id, org_id IS NULL) — fallback
     * 3. Global default (both NULL) — last resort
     */
    private SystemConfiguration resolveConfiguration(UUID clientId, UUID orgId) {
        if (orgId != null) {
            Optional<SystemConfiguration> branchOpt = repository.findFirstByClientIdAndOrgId(clientId, orgId);
            if (branchOpt.isPresent()) {
                SystemConfiguration branchConfig = branchOpt.get();
                SystemConfiguration tenantConfig = getOrCreateTenantConfiguration(clientId);
                // Inherit Razorpay credentials from tenant settings if not set on branch
                if ((branchConfig.getRazorpayKeyId() == null || branchConfig.getRazorpayKeyId().isBlank())
                        && tenantConfig.getRazorpayKeyId() != null && !tenantConfig.getRazorpayKeyId().isBlank()) {
                    branchConfig.setRazorpayKeyId(tenantConfig.getRazorpayKeyId());
                }
                if ((branchConfig.getRazorpayKeySecret() == null || branchConfig.getRazorpayKeySecret().isBlank())
                        && tenantConfig.getRazorpayKeySecret() != null && !tenantConfig.getRazorpayKeySecret().isBlank()) {
                    branchConfig.setRazorpayKeySecret(tenantConfig.getRazorpayKeySecret());
                }
                if (!branchConfig.isOnlinePaymentEnabled() && tenantConfig.isOnlinePaymentEnabled()) {
                    branchConfig.setOnlinePaymentEnabled(true);
                }
                return branchConfig;
            }
        }
        return getOrCreateTenantConfiguration(clientId);
    }

    private SystemConfiguration getOrCreateTenantConfiguration(UUID clientId) {
        return repository.findFirstByClientIdAndOrgIdIsNull(clientId)
                .orElseGet(() -> createDefaultConfig(clientId));
    }

    private SystemConfiguration getGlobalConfiguration() {
        return repository.findFirstByClientIdIsNullAndOrgIdIsNullOrderByCreatedAtAsc()
                .orElseGet(() -> createDefaultConfig(null));
    }

    private SystemConfiguration createDefaultConfig(UUID clientId) {
        SystemConfiguration config = SystemConfiguration.builder()
                .clientId(clientId)
                .orgId(null)
                .qrOrderingEnabled(true)
                .sendToKitchenEnabled(true)
                .customerAgeEnabled(false)
                .discountEnabled(true)
                .purchaseEnabled(true)
                .barcodeScannerEnabled(false)
                .userGuideEnabled(false)
                .payrollEnabled(false)
                .mcpEnabled(false)
                .takeawayAutoPrintKotOnSettle(false)
                .cashDrawerEnabled(false)
                .cashDrawerAutoOpenOnSale(true)
                .cashDrawerAutoOpenOnOrderSettle(true)
                .cashDrawerOpenTenders("CASH")
                .cashDrawerManualReasonRequired(true)
                .highlightPosEnabled(true)
                .takeawayHideKitchenMode(false)
                .dineInAutoPrintKotOnSettle(false)
                .defaultBillingUiMode("board")
                .salesVersion("v1")
                .posV2Enabled(false)
                .nonStockSalesPolicy("NONE")
                .nonStockTransferPolicy("NONE")
                .costingMethod("AVERAGE_PO")
                .offlineSyncEnabled(false)
                .offlineSyncInterval(60)
                .offlineLeaseBlockSize(100)
                .offlineFailOpenPayments(false)
                .offlineLocalEncryption(false)
                .taxEnabled(false)
                .taxLabelGlobal("GST")
                .taxRatesJson("[]")
                .pricesIncludeTax(false)
                .taxSplitEnabled(true)
                .currencySymbol("")
                .currencyPosition("before")
                .roundOffMode("automatic")
                .roundOffAutoFactor(java.math.BigDecimal.ONE)
                .roundOffManualLimit(java.math.BigDecimal.TEN)
                .build();
        return repository.save(config);
    }

    private SystemConfiguration cloneConfiguration(SystemConfiguration source) {
        return SystemConfiguration.builder()
                .clientId(source.getClientId())
                .orgId(source.getOrgId())
                .onlinePaymentEnabled(source.isOnlinePaymentEnabled())
                .razorpayKeyId(source.getRazorpayKeyId())
                .razorpayKeySecret(source.getRazorpayKeySecret())
                .upiQrOnBillEnabled(source.isUpiQrOnBillEnabled())
                .upiQrOnPosEnabled(source.isUpiQrOnPosEnabled())
                .menuImagesEnabled(source.isMenuImagesEnabled())
                .creditEnabled(source.isCreditEnabled())
                .creditAllocationMode(normalizeCreditAllocationMode(source.getCreditAllocationMode()))
                .categorySortMode(com.restaurant.pos.product.domain.CategorySortMode.fromValue(source.getCategorySortMode()).name())
                .tableManagementEnabled(source.isTableManagementEnabled())
                .qrOrderingEnabled(source.isQrOrderingEnabled())
                .inventoryEnabled(source.isInventoryEnabled())
                .purchaseEnabled(source.isPurchaseEnabled())
                .productionEnabled(source.isProductionEnabled())
                .customersEnabled(source.isCustomersEnabled())
                .loyaltyEnabled(source.isLoyaltyEnabled())
                .sendToKitchenEnabled(source.isSendToKitchenEnabled())
                .onlineDeliveryEnabled(source.isOnlineDeliveryEnabled())
                .allowMultipleCustomersPerOrder(source.isAllowMultipleCustomersPerOrder())
                .customerAgeEnabled(source.isCustomerAgeEnabled())
                .posProductListingEnabled(source.isPosProductListingEnabled())
                .discountEnabled(source.isDiscountEnabled())
                .barcodeScannerEnabled(source.isBarcodeScannerEnabled())
                .userGuideEnabled(source.isUserGuideEnabled())
                .payrollEnabled(source.isPayrollEnabled())
                .mcpEnabled(source.isMcpEnabled())
                .takeawayAutoPrintKotOnSettle(source.isTakeawayAutoPrintKotOnSettle())
                .cashDrawerEnabled(source.isCashDrawerEnabled())
                .cashDrawerAutoOpenOnSale(source.isCashDrawerAutoOpenOnSale())
                .cashDrawerAutoOpenOnOrderSettle(source.isCashDrawerAutoOpenOnOrderSettle())
                .cashDrawerOpenTenders(source.getCashDrawerOpenTenders())
                .cashDrawerManualReasonRequired(source.isCashDrawerManualReasonRequired())
                .highlightPosEnabled(source.isHighlightPosEnabled())
                .takeawayHideKitchenMode(source.isTakeawayHideKitchenMode())
                .dineInAutoPrintKotOnSettle(source.isDineInAutoPrintKotOnSettle())
                .dineInHideKitchenMode(source.isDineInHideKitchenMode())
                .defaultBillingUiMode(source.getDefaultBillingUiMode())
                .nonStockSalesPolicy(source.getNonStockSalesPolicy() != null ? source.getNonStockSalesPolicy() : "NONE")
                .nonStockTransferPolicy(source.getNonStockTransferPolicy() != null ? source.getNonStockTransferPolicy() : "NONE")
                .costingMethod(source.getCostingMethod() != null ? source.getCostingMethod() : "AVERAGE_PO")
                .offlineSyncEnabled(source.isOfflineSyncEnabled())
                .offlineSyncInterval(source.getOfflineSyncInterval())
                .offlineLeaseBlockSize(source.getOfflineLeaseBlockSize())
                .offlineFailOpenPayments(source.isOfflineFailOpenPayments())
                .offlineLocalEncryption(source.isOfflineLocalEncryption())
                .roundOffEnabled(source.isRoundOffEnabled())
                .roundOffMode(source.getRoundOffMode())
                .roundOffAutoFactor(source.getRoundOffAutoFactor())
                .roundOffManualLimit(source.getRoundOffManualLimit())
                .taxEnabled(source.isTaxEnabled())
                .taxLabelGlobal(source.getTaxLabelGlobal())
                .taxRatesJson(source.getTaxRatesJson())
                .taxDefaultId(source.getTaxDefaultId())
                .pricesIncludeTax(source.isPricesIncludeTax())
                .taxSplitEnabled(source.isTaxSplitEnabled())
                .currencySymbol(source.getCurrencySymbol())
                .currencyPosition(source.getCurrencyPosition())
                .billFooter(source.getBillFooter())
                .printLogoBitmap(source.getPrintLogoBitmap())
                .printLogoCols(source.getPrintLogoCols())
                .printLogoRows(source.getPrintLogoRows())
                .paperMm(source.getPaperMm())
                .printCols(source.getPrintCols())
                .printLeftMarginDots(source.getPrintLeftMarginDots())
                .printRightMarginDots(source.getPrintRightMarginDots())
                .printAutoCut(source.isPrintAutoCut())
                .printSoundAlert(source.isPrintSoundAlert())
                .printWinListUrl(source.getPrintWinListUrl())
                .printWinPostUrl(source.getPrintWinPostUrl())
                .disableEscMargins(source.isDisableEscMargins())
                .build();
    }

    /**
     * Default currency from Currency Master: the single source of truth for the
     * symbol and ISO code shown to users. Org-level default wins over client-level.
     */
    public String resolveDefaultCurrencyCode(UUID clientId, UUID orgId) {
        if (clientId == null) {
            return null;
        }
        return findDefaultCurrency(clientId, orgId).map(com.restaurant.pos.purchasing.domain.Currency::getCode).orElse(null);
    }

    private Optional<com.restaurant.pos.purchasing.domain.Currency> findDefaultCurrency(UUID clientId, UUID orgId) {
        Optional<com.restaurant.pos.purchasing.domain.Currency> defaultCurrencyOpt = Optional.empty();
        if (orgId != null) {
            defaultCurrencyOpt = currencyRepository
                    .findByClientIdAndOrgIdAndIsDefaultTrue(clientId, orgId)
                    .stream()
                    .findFirst();
        }
        if (defaultCurrencyOpt.isEmpty()) {
            defaultCurrencyOpt = currencyRepository.findByClientIdAndIsDefaultTrue(clientId)
                    .stream()
                    .findFirst();
        }
        return defaultCurrencyOpt;
    }

    private String resolveLogoUrl(UUID clientId, UUID orgId) {
        String logoUrl = null;
        if (clientId != null) {
            var clientOpt = clientRepository.findById(clientId);
            if (clientOpt.isPresent()) {
                logoUrl = clientOpt.get().getLogoUrl();
            }
        }
        if (orgId != null) {
            var orgOpt = organizationRepository.findById(orgId);
            if (orgOpt.isPresent() && orgOpt.get().getLogoUrl() != null && !orgOpt.get().getLogoUrl().isBlank()) {
                logoUrl = orgOpt.get().getLogoUrl();
            }
        }
        return logoUrl;
    }

    private ConfigurationDto mapToDto(SystemConfiguration entity) {
        UUID orgId = entity.getOrgId();
        if (orgId == null) {
            try {
                orgId = SecurityUtils.isSuperAdmin()
                        ? TenantContext.getCurrentOrg()
                        : (UserContext.getContext() != null ? UserContext.getContext().getOrgId() : null);
            } catch (Exception e) {
                // Ignore context errors in background tasks or tests
            }
        }
        String resolvedLogoUrl = resolveLogoUrl(entity.getClientId(), orgId);

        Integer decimalPlaces = 2;
        String currencySymbol = "";
        String currencyCode = null;

        if (entity.getClientId() != null) {
            try {
                Optional<com.restaurant.pos.purchasing.domain.Currency> defaultCurrencyOpt =
                        findDefaultCurrency(entity.getClientId(), orgId);

                if (defaultCurrencyOpt.isPresent()) {
                    var currency = defaultCurrencyOpt.get();
                    decimalPlaces = currency.getDecimalPlaces() != null ? currency.getDecimalPlaces() : 2;
                    currencySymbol = currency.getSymbol() != null ? currency.getSymbol() : "";
                    currencyCode = currency.getCode();
                }
            } catch (Exception e) {
                log.warn("Failed to fetch default currency details for client {}, org {}", entity.getClientId(), orgId,
                        e);
            }
        }

        Client client = null;
        if (entity.getClientId() != null) {
            client = clientRepository.findById(entity.getClientId()).orElse(null);
        }

        com.restaurant.pos.client.domain.Organization org = null;
        if (orgId != null) {
            org = organizationRepository.findById(orgId).orElse(null);
        }

        String resolvedRestaurantName = org != null ? org.getName() : (client != null ? client.getName() : null);
        String resolvedPhone = org != null ? org.getPhone() : (client != null ? client.getPhone() : null);
        String resolvedGstin = (org != null && org.getGstin() != null && !org.getGstin().isBlank()) 
                ? org.getGstin() 
                : (client != null ? client.getGstNumber() : null);
        String resolvedFssai = client != null ? client.getFssaiNumber() : null;
        String resolvedAddress = org != null ? org.getAddress() : (client != null ? client.getAddress() : null);
        String resolvedPincode = org != null ? org.getPinCode() : (client != null ? client.getPinCode() : null);
        String resolvedTimezone = org != null ? org.getTimezone() : (client != null ? client.getTimezone() : null);
        String resolvedUpiId = (org != null && org.getUpiId() != null && !org.getUpiId().isBlank())
                ? org.getUpiId().trim()
                : null;
        String resolvedUpiPayeeName = (org != null && org.getUpiPayeeName() != null && !org.getUpiPayeeName().isBlank())
                ? org.getUpiPayeeName().trim()
                : resolvedRestaurantName;

        return ConfigurationDto.builder()
                .onlinePaymentEnabled(entity.isOnlinePaymentEnabled())
                .razorpayKeyId(entity.getRazorpayKeyId())
                .razorpayKeySecret(entity.getRazorpayKeySecret())
                .upiId(resolvedUpiId)
                .upiPayeeName(resolvedUpiPayeeName)
                .upiQrOnBillEnabled(entity.isUpiQrOnBillEnabled())
                .upiQrOnPosEnabled(entity.isUpiQrOnPosEnabled())
                .menuImagesEnabled(entity.isMenuImagesEnabled())
                .creditEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.CREDIT_LEDGER, entity.isCreditEnabled()))
                .creditAllocationMode(normalizeCreditAllocationMode(entity.getCreditAllocationMode()))
                .categorySortMode(com.restaurant.pos.product.domain.CategorySortMode.fromValue(entity.getCategorySortMode()).name())
                .tableManagementEnabled(entity.isTableManagementEnabled())
                .qrOrderingEnabled(entity.isQrOrderingEnabled())
                .inventoryEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.INVENTORY, entity.isInventoryEnabled()))
                .purchaseEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.INVENTORY, entity.isPurchaseEnabled()))
                .productionEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.INVENTORY, entity.isProductionEnabled()))
                .customersEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.CRM, entity.isCustomersEnabled()))
                .loyaltyEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.CRM, entity.isLoyaltyEnabled()))
                .sendToKitchenEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.KOT, entity.isSendToKitchenEnabled()))
                .onlineDeliveryEnabled(entity.isOnlineDeliveryEnabled())
                .allowMultipleCustomersPerOrder(entity.isAllowMultipleCustomersPerOrder())
                .customerAgeEnabled(entity.isCustomerAgeEnabled())
                .posProductListingEnabled(entity.isPosProductListingEnabled())
                .discountEnabled(entity.isDiscountEnabled())
                .barcodeScannerEnabled(isFeatureEnabled(entity.getClientId(), orgId, ModuleName.BARCODE_SCANNER, entity.isBarcodeScannerEnabled()))
                .userGuideEnabled(entity.isUserGuideEnabled())
                .payrollEnabled(entity.isPayrollEnabled())
                .mcpEnabled(MCP_AVAILABLE && entity.isMcpEnabled())
                .takeawayAutoPrintKotOnSettle(entity.isTakeawayAutoPrintKotOnSettle())
                .cashDrawerEnabled(entity.isCashDrawerEnabled())
                .cashDrawerAutoOpenOnSale(entity.isCashDrawerAutoOpenOnSale())
                .cashDrawerAutoOpenOnOrderSettle(entity.isCashDrawerAutoOpenOnOrderSettle())
                .cashDrawerOpenTenders(entity.getCashDrawerOpenTenders() != null ? entity.getCashDrawerOpenTenders() : "CASH")
                .cashDrawerManualReasonRequired(entity.isCashDrawerManualReasonRequired())
                .highlightPosEnabled(entity.isHighlightPosEnabled())
                .takeawayHideKitchenMode(entity.isTakeawayHideKitchenMode())
                .dineInAutoPrintKotOnSettle(entity.isDineInAutoPrintKotOnSettle())
                .dineInHideKitchenMode(entity.isDineInHideKitchenMode())
                .defaultBillingUiMode(entity.getDefaultBillingUiMode() != null ? entity.getDefaultBillingUiMode() : "board")
                .salesVersion(entity.getSalesVersion() != null && "v2".equalsIgnoreCase(entity.getSalesVersion()) ? "v2" : "v1")
                .posV2Enabled(entity.getSalesVersion() != null && "v2".equalsIgnoreCase(entity.getSalesVersion()))
                .nonStockSalesPolicy(entity.getNonStockSalesPolicy() != null ? entity.getNonStockSalesPolicy() : "NONE")
                .nonStockTransferPolicy(entity.getNonStockTransferPolicy() != null ? entity.getNonStockTransferPolicy() : "NONE")
                .costingMethod(entity.getCostingMethod() != null ? entity.getCostingMethod() : "AVERAGE_PO")
                .offlineSyncEnabled(entity.isOfflineSyncEnabled())
                .offlineSyncInterval(entity.getOfflineSyncInterval())
                .offlineLeaseBlockSize(entity.getOfflineLeaseBlockSize())
                .offlineFailOpenPayments(entity.isOfflineFailOpenPayments())
                .offlineLocalEncryption(entity.isOfflineLocalEncryption())
                .roundOffEnabled(entity.isRoundOffEnabled())
                .roundOffMode(entity.getRoundOffMode())
                .roundOffAutoFactor(entity.getRoundOffAutoFactor())
                .roundOffManualLimit(entity.getRoundOffManualLimit())
                .taxEnabled(entity.isTaxEnabled())
                .taxLabelGlobal(entity.getTaxLabelGlobal())
                .taxRates(parseTaxRates(entity.getTaxRatesJson()))
                .taxDefaultId(entity.getTaxDefaultId())
                .pricesIncludeTax(entity.isPricesIncludeTax())
                .taxSplitEnabled(entity.isTaxSplitEnabled())
                .currencySymbol(currencySymbol)
                .currencyCode(currencyCode)
                .currencyPosition(entity.getCurrencyPosition())
                .currencyDecimalPlaces(decimalPlaces)
                .billFooter(entity.getBillFooter())
                .printLogoBitmap(entity.getPrintLogoBitmap())
                .printLogoCols(entity.getPrintLogoCols())
                .printLogoRows(entity.getPrintLogoRows())
                .paperMm(entity.getPaperMm())
                .printCols(entity.getPrintCols())
                .printLeftMarginDots(entity.getPrintLeftMarginDots())
                .printRightMarginDots(entity.getPrintRightMarginDots())
                .printAutoCut(entity.isPrintAutoCut())
                .printSoundAlert(entity.isPrintSoundAlert())
                .printWinListUrl(entity.getPrintWinListUrl())
                .printWinPostUrl(entity.getPrintWinPostUrl())
                .disableEscMargins(entity.isDisableEscMargins())
                .logoUrl(resolvedLogoUrl)
                .restaurantName(resolvedRestaurantName)
                .phone(resolvedPhone)
                .gstin(resolvedGstin)
                .fssaiLicense(resolvedFssai)
                .shippingAddressLine1(resolvedAddress)
                .shippingPincode(resolvedPincode)
                .timezone(resolvedTimezone)
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    private void updateEntityFromDto(SystemConfiguration entity, ConfigurationDto dto) {
        entity.setOnlinePaymentEnabled(dto.isOnlinePaymentEnabled());
        if (dto.getRazorpayKeyId() != null) entity.setRazorpayKeyId(dto.getRazorpayKeyId().trim());
        if (dto.getRazorpayKeySecret() != null && !dto.getRazorpayKeySecret().isBlank()) {
            entity.setRazorpayKeySecret(dto.getRazorpayKeySecret().trim());
        }
        if (dto.getUpiId() != null) entity.setUpiId(dto.getUpiId().trim());
        if (dto.getUpiPayeeName() != null) entity.setUpiPayeeName(dto.getUpiPayeeName().trim());
        entity.setUpiQrOnBillEnabled(dto.isUpiQrOnBillEnabled());
        entity.setUpiQrOnPosEnabled(dto.isUpiQrOnPosEnabled());
        entity.setMenuImagesEnabled(dto.isMenuImagesEnabled());
        entity.setCreditEnabled(dto.isCreditEnabled());
        entity.setCreditAllocationMode(normalizeCreditAllocationMode(dto.getCreditAllocationMode()));
        entity.setCategorySortMode(com.restaurant.pos.product.domain.CategorySortMode.fromValue(dto.getCategorySortMode()).name());
        entity.setTableManagementEnabled(dto.isTableManagementEnabled());
        entity.setQrOrderingEnabled(dto.isQrOrderingEnabled());
        entity.setInventoryEnabled(dto.isInventoryEnabled());
        entity.setPurchaseEnabled(dto.isPurchaseEnabled());
        entity.setProductionEnabled(dto.isProductionEnabled());
        entity.setCustomersEnabled(dto.isCustomersEnabled());
        entity.setLoyaltyEnabled(dto.isLoyaltyEnabled());
        entity.setSendToKitchenEnabled(dto.isSendToKitchenEnabled());
        entity.setOnlineDeliveryEnabled(dto.isOnlineDeliveryEnabled());
        entity.setAllowMultipleCustomersPerOrder(dto.isAllowMultipleCustomersPerOrder());
        entity.setCustomerAgeEnabled(dto.isCustomerAgeEnabled());
        entity.setPosProductListingEnabled(dto.isPosProductListingEnabled());
        entity.setDiscountEnabled(dto.isDiscountEnabled());
        entity.setBarcodeScannerEnabled(dto.isBarcodeScannerEnabled());
        entity.setUserGuideEnabled(dto.isUserGuideEnabled());
        entity.setPayrollEnabled(dto.isPayrollEnabled());
        entity.setMcpEnabled(MCP_AVAILABLE && dto.isMcpEnabled());
        entity.setTakeawayAutoPrintKotOnSettle(dto.isTakeawayAutoPrintKotOnSettle());
        entity.setCashDrawerEnabled(dto.isCashDrawerEnabled());
        entity.setCashDrawerAutoOpenOnSale(dto.isCashDrawerAutoOpenOnSale());
        entity.setCashDrawerAutoOpenOnOrderSettle(dto.isCashDrawerAutoOpenOnOrderSettle());
        entity.setCashDrawerOpenTenders(com.restaurant.pos.cashdrawer.domain.CashDrawerTenders.normalize(dto.getCashDrawerOpenTenders()));
        entity.setCashDrawerManualReasonRequired(dto.isCashDrawerManualReasonRequired());
        entity.setHighlightPosEnabled(dto.isHighlightPosEnabled());
        entity.setTakeawayHideKitchenMode(dto.isTakeawayHideKitchenMode());
        entity.setDineInAutoPrintKotOnSettle(dto.isDineInAutoPrintKotOnSettle());
        entity.setDineInHideKitchenMode(dto.isDineInHideKitchenMode());
        if (dto.getDefaultBillingUiMode() != null) entity.setDefaultBillingUiMode(dto.getDefaultBillingUiMode());
        if (dto.getSalesVersion() != null) {
            entity.setSalesVersion(dto.getSalesVersion().toLowerCase());
            entity.setPosV2Enabled(!"v1".equalsIgnoreCase(dto.getSalesVersion()));
        } else {
            entity.setPosV2Enabled(dto.isPosV2Enabled());
            entity.setSalesVersion(dto.isPosV2Enabled() ? "v2" : "v1");
        }
        if (dto.getNonStockSalesPolicy() != null) {
            entity.setNonStockSalesPolicy(dto.getNonStockSalesPolicy().trim().toUpperCase());
        }
        if (dto.getNonStockTransferPolicy() != null) {
            entity.setNonStockTransferPolicy(dto.getNonStockTransferPolicy().trim().toUpperCase());
        }
        if (dto.getCostingMethod() != null) {
            entity.setCostingMethod(com.restaurant.pos.costing.domain.CostingMethod
                    .fromString(dto.getCostingMethod()).name());
        }
        entity.setOfflineSyncEnabled(dto.isOfflineSyncEnabled());
        entity.setOfflineSyncInterval(dto.getOfflineSyncInterval());
        entity.setOfflineFailOpenPayments(dto.isOfflineFailOpenPayments());
        entity.setOfflineLocalEncryption(dto.isOfflineLocalEncryption());
        entity.setRoundOffEnabled(dto.isRoundOffEnabled());
        entity.setRoundOffMode(dto.getRoundOffMode());
        entity.setRoundOffAutoFactor(dto.getRoundOffAutoFactor());
        entity.setRoundOffManualLimit(dto.getRoundOffManualLimit());
        entity.setTaxEnabled(dto.isTaxEnabled());
        if (dto.getTaxLabelGlobal() != null) entity.setTaxLabelGlobal(dto.getTaxLabelGlobal());
        entity.setTaxRatesJson(serializeTaxRates(dto.getTaxRates()));
        entity.setTaxDefaultId(dto.getTaxDefaultId());
        entity.setPricesIncludeTax(dto.isPricesIncludeTax());
        entity.setTaxSplitEnabled(dto.isTaxSplitEnabled());
        if (dto.getCurrencySymbol() != null) entity.setCurrencySymbol(dto.getCurrencySymbol());
        if (dto.getCurrencyPosition() != null) entity.setCurrencyPosition(dto.getCurrencyPosition());

        // Receipt Customization
        entity.setBillFooter(dto.getBillFooter());
        entity.setPrintLogoBitmap(dto.getPrintLogoBitmap());
        entity.setPrintLogoCols(dto.getPrintLogoCols());
        entity.setPrintLogoRows(dto.getPrintLogoRows());

        // Hardware & Paper
        if (dto.getPaperMm() != null) entity.setPaperMm(dto.getPaperMm());
        if (dto.getPrintCols() != null) entity.setPrintCols(dto.getPrintCols());
        if (dto.getPrintLeftMarginDots() != null) entity.setPrintLeftMarginDots(dto.getPrintLeftMarginDots());
        if (dto.getPrintRightMarginDots() != null)
            entity.setPrintRightMarginDots(dto.getPrintRightMarginDots());
        entity.setPrintAutoCut(dto.isPrintAutoCut());
        entity.setPrintSoundAlert(dto.isPrintSoundAlert());
        if (dto.getPrintWinListUrl() != null) entity.setPrintWinListUrl(dto.getPrintWinListUrl());
        if (dto.getPrintWinPostUrl() != null) entity.setPrintWinPostUrl(dto.getPrintWinPostUrl());
        entity.setDisableEscMargins(dto.isDisableEscMargins());
    }

    private List<Object> parseTaxRates(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        try {
            return objectMapper.readValue(json, new TypeReference<List<Object>>(){});
        } catch (Exception e) {
            log.error("Failed to parse tax rates JSON", e);
            return Collections.emptyList();
        }
    }

    private String serializeTaxRates(List<Object> rates) {
        if (rates == null) return "[]";
        try {
            return objectMapper.writeValueAsString(rates);
        } catch (Exception e) {
            log.error("Failed to serialize tax rates", e);
            return "[]";
        }
    }

    private String normalizeCreditAllocationMode(String value) {
        if (value == null || value.isBlank()) {
            return "OLDEST_FIRST";
        }
        String normalized = value.trim().toUpperCase(java.util.Locale.ROOT);
        return "MANUAL".equals(normalized) ? "MANUAL" : "OLDEST_FIRST";
    }

    private void validateModuleSubscriptions(UUID clientId, UUID orgId, ConfigurationDto dto) {
        // 1. Check if client has a TRIAL subscription that is still active
        Optional<Client> clientOpt = clientRepository.findById(clientId);
        if (clientOpt.isPresent()) {
            Client client = clientOpt.get();
            String status = client.getSubscriptionStatus();
            if (status != null) {
                status = status.trim().toUpperCase();
                if ("TRIAL".equals(status) && client.getSubscriptionExpiryDate() != null && client.getSubscriptionExpiryDate().isAfter(java.time.LocalDateTime.now())) {
                    return; // Free trial gives access to all features
                }
            }
        }

        // 2. Map configuration features to module enums and check subscriptions
        if (dto.isSendToKitchenEnabled() && !isModuleActive(clientId, orgId, ModuleName.KOT)) {
            throw new BusinessException("Subscription required: Kitchen Order Ticket (KOT) is not active. Please visit the billing center.");
        }
        if ((dto.isInventoryEnabled() || dto.isPurchaseEnabled()) && !isModuleActive(clientId, orgId, ModuleName.INVENTORY)) {
            throw new BusinessException("Subscription required: Inventory & Purchase ERP is not active. Please visit the billing center.");
        }
        if (dto.isCreditEnabled() && !isModuleActive(clientId, orgId, ModuleName.CREDIT_LEDGER)) {
            throw new BusinessException("Subscription required: Credit Ledger (Udhaar) is not active. Please visit the billing center.");
        }
        if ((dto.isCustomersEnabled() || dto.isLoyaltyEnabled()) && !isModuleActive(clientId, orgId, ModuleName.CRM)) {
            throw new BusinessException("Subscription required: Customer CRM & Loyalty is not active. Please visit the billing center.");
        }
        if (dto.isBarcodeScannerEnabled() && !isModuleActive(clientId, orgId, ModuleName.BARCODE_SCANNER)) {
            throw new BusinessException("Subscription required: Barcode Scanner Module is not active. Please visit the billing center.");
        }
    }

    private boolean isFeatureEnabled(UUID clientId, UUID orgId, ModuleName module, boolean configValue) {
        if (!configValue) {
            return false;
        }
        if (clientId == null) {
            return true;
        }
        Optional<Client> clientOpt = clientRepository.findById(clientId);
        if (clientOpt.isPresent()) {
            Client client = clientOpt.get();
            String status = client.getSubscriptionStatus();
            if (status != null) {
                status = status.trim().toUpperCase();
                if ("TRIAL".equals(status) && client.getSubscriptionExpiryDate() != null && client.getSubscriptionExpiryDate().isAfter(java.time.LocalDateTime.now())) {
                    return true;
                }
            }
        }
        return isModuleActive(clientId, orgId, module);
    }

    public boolean isModuleActive(UUID clientId, UUID orgId, ModuleName moduleName) {
        // Base plan features (Table QR, Menu Images, Online Delivery) are active for all clients with an active base subscription
        if (moduleName == ModuleName.TABLE_QR || moduleName == ModuleName.MENU_IMAGES || moduleName == ModuleName.ONLINE_DELIVERY) {
            if (clientId == null) {
                return true;
            }
            boolean baseActive = false;
            Optional<Client> clientOpt = clientRepository.findById(clientId);
            if (clientOpt.isPresent() && clientOpt.get().isSubscriptionActive()) {
                baseActive = true;
            }
            if (!baseActive && orgId != null) {
                var orgOpt = organizationRepository.findById(orgId);
                if (orgOpt.isPresent() && orgOpt.get().isSubscriptionActive()) {
                    baseActive = true;
                }
            }
            if (baseActive) {
                return true;
            }
        }

        List<ClientSubscriptionModule> activeModules = clientSubscriptionModuleRepository.findByClientId(clientId);
        for (ClientSubscriptionModule m : activeModules) {
            if (m.getModuleName() == moduleName && "ACTIVE".equalsIgnoreCase(m.getStatus())) {
                if (m.getExpiryDate() == null || m.getExpiryDate().isAfter(java.time.LocalDateTime.now())) {
                    if (m.getOrgId() == null || m.getOrgId().equals(orgId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
