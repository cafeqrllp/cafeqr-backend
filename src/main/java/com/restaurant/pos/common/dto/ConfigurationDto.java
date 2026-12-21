package com.restaurant.pos.common.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConfigurationDto {
    // Power Modules
    private boolean onlinePaymentEnabled;
    private String razorpayKeyId;
    private String razorpayKeySecret;
    private String upiId;
    private String upiPayeeName;
    @Builder.Default
    private boolean upiQrOnBillEnabled = true;
    @Builder.Default
    private boolean upiQrOnPosEnabled = true;
    private boolean menuImagesEnabled;
    private boolean creditEnabled;
    @Builder.Default
    private String creditAllocationMode = "OLDEST_FIRST";
    @Builder.Default
    private String categorySortMode = "NAME_ASC";
    private boolean tableManagementEnabled;
    private boolean qrOrderingEnabled;
    private boolean inventoryEnabled;
    private boolean productionEnabled;
    private boolean customersEnabled;
    private boolean loyaltyEnabled;
    private boolean sendToKitchenEnabled;
    private boolean onlineDeliveryEnabled;
    private boolean allowMultipleCustomersPerOrder;
    private boolean customerAgeEnabled;
    private boolean posProductListingEnabled;
    private boolean discountEnabled;
    private boolean purchaseEnabled;
    private boolean barcodeScannerEnabled;
    @Builder.Default
    private boolean userGuideEnabled = false;
    @Builder.Default
    private boolean payrollEnabled = false;
    @Builder.Default
    private boolean mcpEnabled = false;
    private boolean takeawayAutoPrintKotOnSettle;
    private boolean cashDrawerEnabled;
    @Builder.Default
    private boolean cashDrawerAutoOpenOnSale = true;
    @Builder.Default
    private boolean cashDrawerAutoOpenOnOrderSettle = true;
    @Builder.Default
    private String cashDrawerOpenTenders = "CASH";
    @Builder.Default
    private boolean cashDrawerManualReasonRequired = true;
    @Builder.Default
    private boolean highlightPosEnabled = true;
    private boolean takeawayHideKitchenMode;
    private boolean dineInAutoPrintKotOnSettle;
    private boolean dineInHideKitchenMode;
    @Builder.Default
    private String defaultBillingUiMode = "board";
    @Builder.Default
    private String salesVersion = "v1";
    @Builder.Default
    private boolean posV2Enabled = false;
    @Builder.Default
    private String nonStockSalesPolicy = "NONE";
    @Builder.Default
    private String nonStockTransferPolicy = "NONE";
    @Builder.Default
    private String costingMethod = "AVERAGE_PO";

    // Offline Sync Capabilities
    private boolean offlineSyncEnabled;
    private Integer offlineSyncInterval;
    private Integer offlineLeaseBlockSize;
    private boolean offlineFailOpenPayments;
    private boolean offlineLocalEncryption;

    // Tax Settings (Stubbed for now as requested - handled in client wise)
    @Builder.Default
    private boolean taxEnabled = false;
    @Builder.Default
    private String taxLabelGlobal = "GST";
    @Builder.Default
    private List<Object> taxRates = Collections.emptyList();
    private String taxDefaultId;
    @Builder.Default
    private boolean pricesIncludeTax = false;
    @Builder.Default
    private boolean taxSplitEnabled = true;

    // Locale
    private String currencySymbol;
    private String currencyCode;
    private String currencyPosition;
    private Integer currencyDecimalPlaces;

    // Round-off
    private boolean roundOffEnabled;
    private String roundOffMode;
    private BigDecimal roundOffAutoFactor;
    private BigDecimal roundOffManualLimit;

    // Receipt (Logo & Footer)
    private String billFooter;
    private String printLogoBitmap;
    private Integer printLogoCols;
    private Integer printLogoRows;

    // Hardware & Paper Settings
    private String paperMm;
    private Integer printCols;
    private Integer printLeftMarginDots;
    private Integer printRightMarginDots;
    private boolean printAutoCut;
    private boolean printSoundAlert;
    private String printWinListUrl;
    private String printWinPostUrl;
    private boolean disableEscMargins;

    private String logoUrl;

    // Business Identity (resolved from Client + Organization)
    private String restaurantName;
    private String phone;
    private String gstin;
    private String fssaiLicense;
    private String shippingAddressLine1;
    private String shippingCity;
    private String shippingAddressState;
    private String shippingPincode;
    private String timezone;

    private LocalDateTime updatedAt;

    // Branch override metadata (not persisted — set by service layer)
    @Builder.Default
    private boolean branchOverride = false;
}
