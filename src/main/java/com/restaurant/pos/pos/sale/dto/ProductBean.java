package com.restaurant.pos.pos.sale.dto;

import com.restaurant.pos.pos.sale.query.PosProductSummaryView;
import com.restaurant.pos.product.domain.ProductChannel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Dedicated product projection bean for the POS Sales Screen.
 * Contains only the fields required for card rendering, pricing, and cart operations.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProductBean {
    private UUID id;
    private String name;
    private String description;
    private BigDecimal price;
    private BigDecimal costPrice;
    private BigDecimal mrp;
    private Boolean isAvailable;
    private String imageUrl;
    private UUID categoryId;
    private String categoryName;
    private String productCode;
    private String barcode;
    private String productType;
    private BigDecimal taxRate;
    private String taxCode;
    private Boolean isPackagedGood;
    private Boolean isVariablePrice;
    private Boolean isVariant;
    private Boolean hasVariants;
    private Integer variantCount;
    private Boolean hasUpsells;
    private Integer upsellCount;
    private String uomName;
    private String uomShortName;
    private Integer uomPrecision;

    /**
     * Channels this product is hidden on (filterable channel names, enum order). Always present
     * (empty when none) so the POS can filter its cached catalog per channel, also offline.
     */
    @Builder.Default
    private List<String> hiddenChannels = new ArrayList<>();

    public static ProductBean from(PosProductSummaryView p, boolean includeImages) {
        return ProductBean.builder()
                .id(p.getId())
                .name(p.getName())
                .description(p.getDescription())
                .price(p.getPrice())
                .costPrice(p.getCostPrice())
                .mrp(p.getMrp())
                .isAvailable(p.getIsAvailable())
                .imageUrl(includeImages ? p.getImageUrl() : null)
                .categoryId(p.getCategoryId())
                .categoryName(p.getCategoryName())
                .productCode(p.getProductCode())
                .barcode(p.getBarcode())
                .productType(p.getProductType())
                .taxRate(p.getTaxRate())
                .taxCode(p.getTaxCode())
                .isPackagedGood(p.getIsPackagedGood())
                .isVariablePrice(p.getIsVariablePrice())
                .isVariant(p.getIsVariant())
                .hasVariants(p.getHasVariants())
                .variantCount(p.getVariantCount())
                .hasUpsells(p.getHasUpsells())
                .upsellCount(p.getUpsellCount())
                .uomName(p.getUomName())
                .uomShortName(p.getUomShortName())
                .uomPrecision(p.getUomPrecision() != null ? p.getUomPrecision() : 0)
                .hiddenChannels(new ArrayList<>(ProductChannel.namesOf(p.getHiddenChannels())))
                .build();
    }
}
