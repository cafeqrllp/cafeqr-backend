package com.restaurant.pos.hardwareorder.domain;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "hardware_orders")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HardwareOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "plan_id", nullable = false)
    private String planId;

    @Column(name = "plan_name", nullable = false)
    private String planName;

    @Column(name = "selected_modules")
    private String selectedModules;

    @Column(name = "customer_name", nullable = false)
    private String customerName;

    @Column(name = "customer_phone", nullable = false)
    private String customerPhone;

    @Column(name = "customer_email", nullable = false)
    private String customerEmail;

    @Column(name = "address_line1")
    private String addressLine1;

    @Column(name = "area")
    private String area;

    @Column(name = "city")
    private String city;

    @Column(name = "state")
    private String state;

    @Column(name = "pincode")
    private String pincode;

    @Column(name = "business_name")
    private String businessName;

    @Builder.Default
    @Column(name = "pos_type")
    private String posType = "RESTAURANT";

    @Builder.Default
    @Column(name = "country")
    private String country = "IN";

    @Column(name = "dial_code")
    private String dialCode;

    @Builder.Default
    @Column(name = "timezone")
    private String timezone = "Asia/Kolkata";

    @Builder.Default
    @Column(name = "local_currency_code")
    private String localCurrencyCode = "INR";

    @Column(name = "provisioned_client_id")
    private UUID provisionedClientId;

    @Column(name = "provisioned_at")
    private LocalDateTime provisionedAt;

    @Column(name = "razorpay_order_id", nullable = false)
    private String razorpayOrderId;

    @Column(name = "razorpay_payment_id")
    private String razorpayPaymentId;

    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Builder.Default
    @Column(name = "currency")
    private String currency = "INR";

    @Builder.Default
    @Column(name = "status", nullable = false)
    private String status = "PENDING";

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
