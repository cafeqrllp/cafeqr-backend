package com.restaurant.pos.common.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "system_configurations")
@EntityListeners(AuditingEntityListener.class)
public class SystemConfiguration {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "client_id")
    private UUID clientId;

    @Column(name = "org_id")
    private UUID orgId;

    // Power Modules (Feature Toggles)
    private boolean onlinePaymentEnabled;
    @Column(name = "razorpay_key_id", length = 100)
    private String razorpayKeyId;
    @Column(name = "razorpay_key_secret", length = 100)
    private String razorpayKeySecret;
    @Column(name = "upi_id", length = 100)
    private String upiId;
    @Column(name = "upi_payee_name", length = 150)
    private String upiPayeeName;
    @Builder.Default
    @Column(name = "upi_qr_on_bill_enabled")
    private boolean upiQrOnBillEnabled = true;
    @Builder.Default
    @Column(name = "upi_qr_on_pos_enabled")
    private boolean upiQrOnPosEnabled = true;
    private boolean menuImagesEnabled;
    private boolean creditEnabled;
    @Column(name = "credit_allocation_mode", length = 30)
    @Builder.Default
    private String creditAllocationMode = "OLDEST_FIRST";
    @Column(name = "category_sort_mode", length = 20)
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
    @Column(name = "user_guide_enabled")
    private boolean userGuideEnabled = false;
    @Builder.Default
    @Column(name = "payroll_enabled")
    private boolean payrollEnabled = false;
    /** "Enable MCP": lets super admins use the Ask CafeQR assistant and connect AI apps (read-only). */
    @Builder.Default
    @Column(name = "mcp_enabled")
    private boolean mcpEnabled = false;
    private boolean takeawayAutoPrintKotOnSettle;
    /** Cash drawer: master switch for drawer kicks on this client/branch. */
    @Builder.Default
    @Column(name = "cash_drawer_enabled")
    private boolean cashDrawerEnabled = false;
    @Builder.Default
    @Column(name = "cash_drawer_auto_open_on_sale")
    private boolean cashDrawerAutoOpenOnSale = true;
    @Builder.Default
    @Column(name = "cash_drawer_auto_open_on_order_settle")
    private boolean cashDrawerAutoOpenOnOrderSettle = true;
    /** Comma separated tender types that open the drawer, e.g. "CASH" or "CASH,CARD". */
    @Builder.Default
    @Column(name = "cash_drawer_open_tenders", length = 100)
    private String cashDrawerOpenTenders = "CASH";
    @Builder.Default
    @Column(name = "cash_drawer_manual_reason_required")
    private boolean cashDrawerManualReasonRequired = true;
    /** Menu highlight: blink the POS card / sidebar link and list POS first. */
    @Builder.Default
    @Column(name = "highlight_pos_enabled")
    private boolean highlightPosEnabled = true;
    private boolean takeawayHideKitchenMode;
    private boolean dineInAutoPrintKotOnSettle;
    private boolean dineInHideKitchenMode;
    @Column(name = "default_billing_ui_mode", length = 20)
    @Builder.Default
    private String defaultBillingUiMode = "board";

    @Column(name = "sales_version", length = 20)
    @Builder.Default
    private String salesVersion = "v1";

    @Column(name = "pos_v2_enabled")
    @Builder.Default
    private boolean posV2Enabled = false;

    @Column(name = "non_stock_sales_policy", length = 20)
    @Builder.Default
    private String nonStockSalesPolicy = "NONE";

    @Column(name = "non_stock_transfer_policy", length = 20)
    @Builder.Default
    private String nonStockTransferPolicy = "NONE";

    /** Inventory costing method: AVERAGE_PO, LAST_PO or STANDARD. */
    @Column(name = "costing_method", length = 20)
    @Builder.Default
    private String costingMethod = "AVERAGE_PO";

    // Offline Sync Capabilities
    private boolean offlineSyncEnabled;
    private Integer offlineSyncInterval;
    private Integer offlineLeaseBlockSize;
    private boolean offlineFailOpenPayments;
    private boolean offlineLocalEncryption;

    // Round-off Engine
    private boolean roundOffEnabled;
    private String roundOffMode;
    private BigDecimal roundOffAutoFactor;
    private BigDecimal roundOffManualLimit;

    // Locale & Global Logic
    private boolean taxEnabled;
    private String taxLabelGlobal;
    @Column(columnDefinition = "TEXT")
    private String taxRatesJson;
    private String taxDefaultId;
    private boolean pricesIncludeTax;
    private boolean taxSplitEnabled;
    private String currencySymbol;
    private String currencyPosition;

    // Receipt Customization
    @Column(columnDefinition = "TEXT")
    private String billFooter;
    @Column(columnDefinition = "TEXT")
    private String printLogoBitmap;
    private Integer printLogoCols;
    private Integer printLogoRows;

    // Hardware & Formatting Settings
    private String paperMm;
    private Integer printCols;
    private Integer printLeftMarginDots;
    private Integer printRightMarginDots;
    private boolean printAutoCut;
    private boolean printSoundAlert;
    private String printWinListUrl;
    private String printWinPostUrl;
    
    @Builder.Default
    @Column(name = "disable_esc_margins")
    private boolean disableEscMargins = false;

    // Auditing
    @CreatedDate
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    @CreatedBy
    private String createdBy;
}
