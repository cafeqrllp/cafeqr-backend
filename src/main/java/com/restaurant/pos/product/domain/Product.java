package com.restaurant.pos.product.domain;

import com.restaurant.pos.common.entity.AuditableEntity;
import com.restaurant.pos.purchasing.domain.PricelistProduct;
import jakarta.persistence.*;
import org.hibernate.annotations.BatchSize;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Data
@Entity
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@JsonIgnoreProperties({"hibernateLazyInitializer", "handler"})
@jakarta.persistence.EntityListeners(com.restaurant.pos.realtime.RealtimeChangeEntityListener.class)
@Table(name = "products")
public class Product extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Builder.Default
    private UUID id = null;

    private String name;
    private String description;

    @Column(nullable = false)
    private BigDecimal price;

    @Builder.Default
    @JsonProperty("isAvailable")
    private boolean isAvailable = true;
    
    @Builder.Default
    @JsonProperty("isDeliveryVisible")
    @Column(name = "is_delivery_visible")
    private boolean isDeliveryVisible = true;

    @JsonIgnore
    @Column(name = "hidden_channels", columnDefinition = "TEXT")
    private String hiddenChannels;

    /** Raw request value for hiddenChannels (null = field absent from request). */
    @Transient
    @JsonProperty("hiddenChannels")
    private List<String> requestedHiddenChannels;

    @JsonIgnore
    public Set<ProductChannel> getHiddenChannelSet() {
        return ProductChannel.parseList(hiddenChannels);
    }

    public void setHiddenChannelSet(Set<ProductChannel> channels) {
        this.hiddenChannels = ProductChannel.toCsv(channels);
    }

    public boolean isVisibleOn(ProductChannel channel) {
        if (isIngredient || (productType != null && "INGREDIENT".equalsIgnoreCase(productType.trim()))) {
            return false;
        }
        return !channel.isFilterable() || !getHiddenChannelSet().contains(channel);
    }

    @Column(columnDefinition = "TEXT")
    private String imageUrl;

    @Column(name = "client_id")
    private UUID clientId;

    @Column(name = "org_id")
    private UUID orgId;

    @Transient
    @JsonProperty("isClientWise")
    private Boolean isClientWise;

    public Boolean getIsClientWise() {
        return isClientWise;
    }

    public void setIsClientWise(Boolean isClientWise) {
        this.isClientWise = isClientWise;
    }

    @PostLoad
    public void postLoad() {
        if (this.isClientWise == null) {
            this.isClientWise = (this.orgId == null || new UUID(0L, 0L).equals(this.orgId));
        }
    }

    // ERP Specific Fields
    private String productType;
    @JsonProperty("isVariant")
    private boolean isVariant;
    @JsonProperty("isPackagedGood")
    private boolean isPackagedGood;
    @JsonProperty("isIngredient")
    private boolean isIngredient;
    @JsonProperty("isVariablePrice")
    private boolean isVariablePrice;
    private String productCode;
    
    // Global ERP Financials & Inventory
    /** Sales tax rate. Purchases use {@link #purchaseTaxRate}; the two are independent. */
    private BigDecimal taxRate;
    private BigDecimal purchaseTaxRate;
    private String taxCode;
    private BigDecimal mrp;
    private BigDecimal costPrice;
    private String barcode;
    private Integer minStockLevel;
    private String kdsStation;

    @Builder.Default
    @JsonProperty("isActive")
    private boolean isActive = true;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    private Category category;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "uom_id")
    private Uom uom;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "default_pricelist_id")
    private com.restaurant.pos.purchasing.domain.Pricelist defaultPricelist;

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("createdAt ASC")
    @Builder.Default
    @BatchSize(size = 20)
    private List<ProductVariantMapping> variantMappings = new ArrayList<>();

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("createdAt ASC")
    @Builder.Default
    @BatchSize(size = 20)
    private List<VariantPricing> variantPricings = new ArrayList<>();

    @OneToMany(mappedBy = "parentProduct", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    @BatchSize(size = 20)
    private List<ProductUpsell> upsells = new ArrayList<>();

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    @BatchSize(size = 20)
    private List<PricelistProduct> pricelistProducts = new ArrayList<>();

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    @BatchSize(size = 20)
    private List<ProductRecipe> recipeLines = new ArrayList<>();
}
