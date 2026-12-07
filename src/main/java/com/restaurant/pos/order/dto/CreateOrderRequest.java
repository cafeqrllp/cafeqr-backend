package com.restaurant.pos.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.restaurant.pos.order.domain.OrderType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.DecimalMin;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data
@Schema(description = "DTO for creating a new order")
@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
public class CreateOrderRequest {

    @NotNull(message = "Order type must not be null")
    @Schema(description = "Type of the order", example = "SALE", requiredMode = Schema.RequiredMode.REQUIRED)
    private OrderType orderType;

    @Schema(description = "Legacy local offline order number")
    private String orderNo;

    @Schema(description = "Optional offline invoice number")
    private String offlineInvoiceNo;

    @Schema(description = "Optional offline payment number")
    private String offlinePaymentNo;

    @Schema(description = "Client-generated idempotency reference. Set to the same value as the Idempotency-Key header so the server can detect and deduplicate retried create requests.", example = "550e8400-e29b-41d4-a716-446655440000")
    private String sourceLocalRef;

    @Schema(description = "Stable operation ID for offline-sync deduplication (distinct from sourceLocalRef)")
    private String sourceOperationId;

    @Schema(description = "Originating device UUID")
    private UUID sourceDeviceId;

    @Schema(description = "Originating terminal UUID")
    private UUID sourceTerminalId;

    @Schema(description = "Sync origin tag (CLOUD_ONLINE, OFFLINE_QUEUE, MAIN_OFFLINE)")
    private String syncOrigin;

    @Schema(description = "Order source tag sent by the POS (ONLINE, OFFLINE). OFFLINE marks a queued offline replay; only used to skip channel-availability checks, not persisted.")
    private String orderSource;

    @Schema(description = "Target dining table UUID")
    private UUID tableId;

    @Schema(description = "Additional table UUIDs to join to this order on creation (dine-in only)")
    private List<UUID> additionalTableIds;

    @Schema(description = "Dining table number")
    private String tableNumber;

    @Schema(description = "Warehouse UUID for inventory tracking")
    private UUID warehouseId;

    @Schema(description = "Supplier/vendor UUID for purchase orders")
    private UUID vendorId;

    @Schema(description = "Pricelist UUID for tax and rate calculations")
    private UUID pricelistId;

    @Schema(description = "Currency UUID")
    private UUID currencyId;

    @Schema(description = "Fulfillment type (DINE_IN, TAKEAWAY, DELIVERY)", example = "DINE_IN")
    private String fulfillmentType;

    @Schema(description = "Primary customer UUID linked to this order")
    private UUID customerId;

    @Schema(description = "Dynamic list of customer details linked to this order")
    private com.fasterxml.jackson.databind.JsonNode customerIds;

    @JsonProperty("isCredit")
    @Schema(description = "Whether this order is being completed as a credit sale")
    private Boolean isCredit;

    @Schema(description = "Credit customer UUID for credit sale workflows")
    private UUID creditCustomerId;

    @Schema(description = "Operational description or notes")
    private String description;

    @Schema(description = "Order remarks or kitchen notes")
    private String remarks;

    @Schema(description = "Reference ID/No")
    private String reference;

    @Schema(description = "Payment method/mode (CASH, BANK_TRANSFER, UPI, CARD, etc.)")
    private String paymentMethod;

    @Schema(description = "Order date/time (ISO-8601 UTC Instant)", example = "2026-05-26T10:00:00Z")
    @JsonProperty("orderDate")
    @com.fasterxml.jackson.annotation.JsonAlias({"order_date", "orderDate"})
    private Instant orderDate;

    @Schema(description = "Initial order status (DRAFT, CONFIRMED). Defaults to DRAFT if omitted.", example = "DRAFT")
    private String orderStatus;

    @Schema(description = "Initial payment status (PENDING, PARTIAL, PAID). Defaults to PENDING if omitted.", example = "PENDING")
    private String paymentStatus;

    @Schema(description = "Pre-calculated total before tax/discount", example = "100.00")
    private BigDecimal totalAmount;

    @Schema(description = "Pre-calculated tax amount", example = "18.00")
    private BigDecimal totalTaxAmount;

    @Schema(description = "Pre-calculated discount amount", example = "0.00")
    private BigDecimal totalDiscountAmount;

    @Schema(description = "Grand total payable", example = "118.00")
    private BigDecimal grandTotal;

    @Schema(description = "Sum of gross_line_amount across all lines (pre-discount face total)", example = "200.00")
    private BigDecimal grossAmount;

    @Schema(description = "Order-level discount type entered by user: PERCENT or AMOUNT", example = "PERCENT")
    private String orderDiscountType;

    @Schema(description = "Order-level discount value entered by user (e.g. 10 for 10%, or 100.00 for flat discount)", example = "10")
    private BigDecimal orderDiscountValue;

    @Schema(description = "Originating source of this discount: MANUAL, QR, COUPON, PROMOTION, LOYALTY", example = "MANUAL")
    private String discountSource;

    @Schema(description = "Amount paid by customer (used for MIXED payment tracking)", example = "118.00")
    private BigDecimal amountPaid;

    @Schema(description = "Round-off adjustment applied at settlement", example = "0.00")
    private BigDecimal roundOffAmount;

    @Schema(description = "Loyalty points redeemed during settlement", example = "10")
    private Integer redeemPoints;

    @Schema(description = "Monetary discount value of loyalty points redeemed", example = "1.00")
    private BigDecimal loyaltyAmount;

    @Schema(description = "Split payment details when paymentMethod is MIXED")
    private List<PaymentSplitRequest> paymentSplits;

    @Schema(description = "Transient print kinds that this terminal will print locally, e.g. KOT or BILL")
    private List<String> skipAutoPrintKinds;

    @Schema(description = "Base64-encoded PDF invoice attachment to dispatch with WhatsApp bill")
    private String pdfBase64;

    @Schema(description = "If true, the server does not send the WhatsApp bill; the POS sends it with the invoice PDF via /api/v1/whatsapp/send-order-bill")
    private Boolean deferWhatsAppDispatch = false;

    @Schema(description = "Whether to bypass warning-level stock shortage checks if confirmed by cashier")
    private Boolean confirmStockWarning = false;

    @NotEmpty(message = "Order lines must not be empty")
    @Valid
    @Schema(description = "List of order items/lines", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<CreateOrderLineRequest> lines;

    @Data
    @Schema(description = "Split payment item for MIXED payment orders")
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public static class PaymentSplitRequest {
        @Schema(description = "Payment method for this split (CASH, ONLINE, UPI, CARD, BANK, CHEQUE)", example = "CASH")
        private String paymentMethod;
        @Schema(description = "Amount for this split", example = "50.00")
        private BigDecimal amount;
        @Schema(description = "Optional transaction reference", example = "TXN12345")
        private String referenceNo;
    }

    @Data
    @Schema(description = "DTO for creating an order line/item")
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public static class CreateOrderLineRequest {
        @Schema(description = "Optional client-generated line UUID for stable request→result mapping")
        private UUID clientLineId;

        @NotNull(message = "Product UUID must not be null")
        @Schema(description = "Product UUID", requiredMode = Schema.RequiredMode.REQUIRED)
        private UUID productId;

        @Schema(description = "Product variant UUID if applicable")
        private UUID variantId;

        @NotNull(message = "Quantity must not be null")
        @DecimalMin(value = "0.01", message = "Quantity must be greater than zero")
        @Schema(description = "Quantity ordered", example = "2.00", requiredMode = Schema.RequiredMode.REQUIRED)
        private BigDecimal quantity;

        @NotNull(message = "Unit price must not be null")
        @DecimalMin(value = "0.00", message = "Unit price must not be negative")
        @Schema(description = "Unit price per product item", example = "10.50", requiredMode = Schema.RequiredMode.REQUIRED)
        private BigDecimal unitPrice;

        @Schema(description = "Tax rate percentage applied", example = "18.00")
        private BigDecimal taxRate;

        @Schema(description = "Calculated tax amount applied", example = "1.89")
        private BigDecimal taxAmount;

        @Schema(description = "Calculated discount amount applied", example = "0.00")
        private BigDecimal discountAmount;

        @Schema(description = "Calculated line total", example = "21.00")
        private BigDecimal lineTotal;

        // ——— Tax Enrichment Fields ———

        @Schema(description = "qty × unit_price (face/MRP) before any discount", example = "50.00")
        private BigDecimal grossLineAmount;

        @Schema(description = "Base price excluding tax (MRP÷(1+rate/100) for inclusive; equals unit_price for exclusive)", example = "42.37")
        private BigDecimal unitPriceExTax;

        @Schema(description = "Taxable base after ALL discounts", example = "38.14")
        private BigDecimal taxableAmount;

        @Schema(description = "Tax type: INCLUSIVE | EXCLUSIVE | NONE", example = "EXCLUSIVE")
        private String taxType;

        @Schema(description = "Snapshot of the actual tax rate at bill time (e.g. 18.0)", example = "18.0")
        private BigDecimal taxSnapshotRate;

        @Schema(description = "Tax code at bill time, e.g. TAX_18", example = "TAX_18")
        private String taxCode;

        @Schema(description = "Human-readable tax label at bill time, e.g. Tax 18%", example = "Tax 18%")
        private String taxName;

        @Schema(description = "User-entered flat line discount (face value). Null if % based.", example = "5.00")
        private BigDecimal manualDiscountAmount;

        @Schema(description = "User-entered % line discount snapshot. Null if flat amount.", example = "10.0")
        private BigDecimal manualDiscountPercent;

        @Schema(description = "Order-level discount allocated to this line (base amount)", example = "4.23")
        private BigDecimal allocatedOrderDiscount;

        @JsonDeserialize(using = StringOrObjectToStringDeserializer.class)
        @Schema(description = "Product name (for display/denormalization)")
        private String productName;

        @JsonDeserialize(using = StringOrObjectToStringDeserializer.class)
        @Schema(description = "Category name (for KOT routing and display)")
        private String categoryName;

        @Schema(description = "Unit of measure (e.g. KG, PCS, BOX)")
        private String unitOfMeasure;

        @Schema(description = "UOM precision/decimals")
        private Integer uomPrecision;

        @Schema(description = "Line summary or operational notes")
        private String description;
    }
}
