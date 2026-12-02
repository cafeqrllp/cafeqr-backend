package com.restaurant.pos.product.service;

import com.restaurant.pos.common.dto.ConfigurationDto;
import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.common.exception.ResourceNotFoundException;
import com.restaurant.pos.common.service.SystemConfigurationService;
import com.restaurant.pos.common.util.SecurityUtils;
import com.restaurant.pos.inventory.repository.StockSnapshotRepository;
import com.restaurant.pos.product.domain.Category;
import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.domain.ProductChannel;
import com.restaurant.pos.product.domain.ProductRecipe;
import com.restaurant.pos.product.domain.Uom;
import com.restaurant.pos.product.domain.VariantGroup;
import com.restaurant.pos.product.domain.VariantOption;
import com.restaurant.pos.product.repository.CategoryRepository;
import com.restaurant.pos.product.repository.ProductRepository;
import com.restaurant.pos.product.repository.UomRepository;
import com.restaurant.pos.product.repository.VariantGroupRepository;
import com.restaurant.pos.product.repository.VariantOptionRepository;
import com.restaurant.pos.purchasing.repository.PricelistRepository;
import com.restaurant.pos.purchasing.domain.Pricelist;
import com.restaurant.pos.product.dto.ProductDetailDto;
import com.restaurant.pos.product.dto.ProductListDto;
import com.restaurant.pos.product.dto.VariantGroupDto;
import com.restaurant.pos.product.dto.VariantOptionDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class ProductService {
    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final UomRepository uomRepository;
    private final VariantGroupRepository variantGroupRepository;
    private final VariantOptionRepository variantOptionRepository;
    private final PricelistRepository pricelistRepository;
    private final SystemConfigurationService systemConfigurationService;
    private final StockSnapshotRepository stockSnapshotRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.restaurant.pos.pos.sale.query.PosCacheInvalidationService posCacheInvalidationService;

    private void invalidatePosCategories(UUID clientId, UUID orgId) {
        if (posCacheInvalidationService != null && clientId != null) {
            try {
                posCacheInvalidationService.invalidateCategories(clientId, orgId);
            } catch (Exception ex) {
                log.warn("Failed to invalidate POS categories cache for clientId={}, orgId={}: {}", clientId, orgId, ex.getMessage());
            }
        }
    }

    private void invalidatePosProducts(UUID clientId, UUID orgId) {
        if (posCacheInvalidationService != null && clientId != null) {
            try {
                posCacheInvalidationService.invalidateProducts(clientId, orgId);
            } catch (Exception ex) {
                log.warn("Failed to invalidate POS products cache for clientId={}, orgId={}: {}", clientId, orgId, ex.getMessage());
            }
        }
    }

    /**
     * Returns true when the current tenant/branch configuration has menuImagesEnabled=true.
     * Falls back to true on any error so that images are never accidentally hidden.
     */
    private boolean isMenuImagesEnabled() {
        try {
            ConfigurationDto cfg = systemConfigurationService.getConfiguration();
            return cfg != null && cfg.isMenuImagesEnabled();
        } catch (Exception e) {
            log.warn("Could not read menuImagesEnabled from configuration, defaulting to true", e);
            return true;
        }
    }

    @Transactional(readOnly = true)
    // @Cacheable(value = "products_categories_v2", key =
    // "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' +
    // T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public List<Category> getCategories() {
        return categoryRepository.findByClientIdAndOrgIdOrGlobal(TenantContext.getCurrentTenant(),
                TenantContext.getCurrentOrg());
    }

    @Transactional
    @CacheEvict(value = "products_categories_v2", key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public Category createCategory(Category category) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();

        // Duplicate Check
        if (categoryRepository.findByNameAndClientIdAndOrgIdOrGlobal(category.getName(), clientId, orgId).isPresent()) {
            throw new BusinessException("Category with this name already exists");
        }

        category.setClientId(clientId);
        category.setOrgId(orgId);
        Category saved = categoryRepository.save(category);
        invalidatePosCategories(clientId, orgId);
        return saved;
    }

    @Transactional
    @CacheEvict(value = "products_categories_v2", key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public Category updateCategory(UUID id, Category category) {
        Category existing = categoryRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));

        validateOwnership(existing.getClientId(), existing.getOrgId(), "Category");

        existing.setName(category.getName());
        existing.setDescription(category.getDescription());
        existing.setActive(category.isActive());
        existing.setImageUrl(category.getImageUrl());
        existing.setSequenceNo(category.getSequenceNo());
        Category saved = categoryRepository.save(existing);
        invalidatePosCategories(existing.getClientId(), existing.getOrgId());
        return saved;
    }

    @Transactional
    @CacheEvict(value = "products_categories_v2", key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public void deleteCategory(UUID id) {
        Category category = categoryRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Category not found"));

        validateOwnership(category.getClientId(), category.getOrgId(), "Category");

        category.setActive(false);
        categoryRepository.save(category);
        invalidatePosCategories(category.getClientId(), category.getOrgId());
    }

    // --- UOM Methods ---

    @Transactional(readOnly = true)
    // @Cacheable(value = "products_uoms_v2", key =
    // "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' +
    // T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public List<Uom> getUoms() {
        return uomRepository.findByClientIdAndOrgIdOrGlobal(TenantContext.getCurrentTenant(),
                TenantContext.getCurrentOrg());
    }

    @Transactional
    // @CacheEvict(value = "products_uoms_v2", key =
    // "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' +
    // T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public Uom createUom(Uom uom) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();

        if (uomRepository.findByNameAndClientIdAndOrgIdOrGlobal(uom.getName(), clientId, orgId).isPresent()) {
            throw new BusinessException("UOM with this name already exists");
        }
        validateUomPrecision(uom);

        uom.setClientId(clientId);
        uom.setOrgId(orgId);
        Uom saved = uomRepository.save(uom);
        if (saved.isDefault()) {
            clearOtherTenantDefaults(saved, clientId, orgId);
        }
        invalidatePosProducts(clientId, orgId);
        return saved;
    }

    @Transactional
    // @CacheEvict(value = "products_uoms_v2", key =
    // "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' +
    // T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public Uom updateUom(UUID id, Uom uom) {
        Uom existing = uomRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("UOM not found"));

        validateOwnership(existing.getClientId(), existing.getOrgId(), "UOM");
        validateUomPrecision(uom);

        existing.setName(uom.getName());
        existing.setShortName(uom.getShortName());
        existing.setActive(uom.isActive());
        existing.setDefault(uom.isDefault());
        existing.setUomPrecision(uom.getUomPrecision());
        Uom saved = uomRepository.save(existing);
        if (saved.isDefault()) {
            clearOtherTenantDefaults(saved, existing.getClientId(), existing.getOrgId());
        }
        productRepository.touchProductsByUom(saved.getId(), java.time.LocalDateTime.now(java.time.ZoneOffset.UTC));
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return saved;
    }

    /**
     * Only one UOM may be the default per tenant. Global (shared) UOMs are left untouched.
     */
    private void clearOtherTenantDefaults(Uom keep, UUID clientId, UUID orgId) {
        if (clientId == null) {
            return;
        }
        uomRepository.findByClientIdAndOrgIdOrGlobal(clientId, orgId).stream()
                .filter(other -> !other.getId().equals(keep.getId()))
                .filter(other -> clientId.equals(other.getClientId()))
                .filter(Uom::isDefault)
                .forEach(other -> {
                    other.setDefault(false);
                    uomRepository.save(other);
                });
    }

    @Transactional
    // @CacheEvict(value = "products_uoms_v2", key =
    // "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' +
    // T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public void deleteUom(UUID id) {
        Uom uom = uomRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("UOM not found"));

        validateOwnership(uom.getClientId(), uom.getOrgId(), "UOM");

        uom.setActive(false);
        uomRepository.save(uom);
    }

    // --- Variant Methods ---

    @Transactional(readOnly = true)
    public List<VariantGroupDto> getVariantGroups() {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        List<VariantGroupDto> groups = variantGroupRepository.findByClientIdAndOrgIdOrGlobal(clientId, orgId)
                .stream()
                .map(this::mapVariantGroupToDto)
                .collect(Collectors.toList());
        log.info("Loaded variant groups. clientId={}, orgId={}, count={}", clientId, orgId, groups.size());
        return groups;
    }

    @Transactional(readOnly = true)
    public List<VariantGroupDto> getVariantGroupsChangedSince(Instant since) {
        if (since == null) {
            return getVariantGroups();
        }
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        LocalDateTime updatedAfter = LocalDateTime.ofInstant(since, ZoneOffset.UTC);
        return variantGroupRepository.findChangedByClientIdAndOrgIdOrGlobal(clientId, orgId, updatedAfter)
                .stream()
                .map(this::mapVariantGroupToDto)
                .collect(Collectors.toList());
    }

    @Transactional
    @CacheEvict(value = { "products_variant_groups_v2", "variant_options" }, allEntries = true)
    public VariantGroupDto createVariantGroup(VariantGroup group) {
        group.setClientId(TenantContext.getCurrentTenant());
        group.setOrgId(TenantContext.getCurrentOrg());

        if (group.getOptions() != null) {
            group.getOptions().forEach(opt -> {
                opt.setGroup(group);
                opt.setClientId(group.getClientId());
                opt.setOrgId(group.getOrgId());
            });
        }
        VariantGroup saved = variantGroupRepository.save(group);
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return mapVariantGroupToDto(saved);
    }

    @Transactional
    @CacheEvict(value = { "products_variant_groups_v2", "variant_options" }, allEntries = true)
    public VariantGroupDto updateVariantGroup(UUID id, VariantGroup group) {
        VariantGroup existing = variantGroupRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Variant Group not found"));

        validateOwnership(existing.getClientId(), existing.getOrgId(), "Variant Group");

        if (existing.isActive() && !group.isActive()) {
            if (productRepository.existsByVariantMappings_VariantGroup_IdAndIsActiveTrue(id)) {
                throw new BusinessException(
                        "Cannot deactivate variant group because it is currently used by active products");
            }
        }

        existing.setName(group.getName());
        existing.setActive(group.isActive());

        // Update Cascade Options
        existing.getOptions().clear();
        if (group.getOptions() != null) {
            group.getOptions().forEach(opt -> {
                opt.setGroup(existing);
                opt.setClientId(existing.getClientId());
                opt.setOrgId(existing.getOrgId());
                existing.getOptions().add(opt);
            });
        }
        VariantGroup saved = variantGroupRepository.save(existing);
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return mapVariantGroupToDto(saved);
    }

    @Transactional
    @CacheEvict(value = { "products_variant_groups_v2", "variant_options" }, allEntries = true)
    public void deleteVariantGroup(UUID id) {
        VariantGroup group = variantGroupRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Variant Group not found"));

        validateOwnership(group.getClientId(), group.getOrgId(), "Variant Group");

        group.setActive(false);
        variantGroupRepository.save(group);
        invalidatePosProducts(group.getClientId(), group.getOrgId());
    }

    @Transactional(readOnly = true)
    public List<VariantOptionDto> getVariantOptionsByGroup(UUID groupId) {
        VariantGroup group = variantGroupRepository.findById(java.util.Objects.requireNonNull(groupId))
                .orElseThrow(() -> new ResourceNotFoundException("Variant Group not found"));
        validateOwnership(group.getClientId(), group.getOrgId(), "Variant Group", false);
        return variantOptionRepository.findByGroup_IdOrderByCreatedAtAsc(groupId)
                .stream()
                .map(option -> mapVariantOptionToDto(option, groupId))
                .collect(Collectors.toList());
    }

    @Transactional
    @CacheEvict(value = { "products_variant_groups_v2", "variant_options" }, allEntries = true)
    public VariantOptionDto createVariantOption(VariantOption option) {
        if (option.getGroup() == null || option.getGroup().getId() == null) {
            throw new BusinessException("Variant Group ID is required");
        }

        VariantGroup group = variantGroupRepository
                .findById(java.util.Objects.requireNonNull(option.getGroup().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Variant Group not found"));

        validateOwnership(group.getClientId(), group.getOrgId(), "Variant Group");

        option.setGroup(group);
        option.setClientId(TenantContext.getCurrentTenant());
        option.setOrgId(effectiveWriteOrgId(group.getOrgId()));
        VariantOption saved = variantOptionRepository.save(option);
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return mapVariantOptionToDto(saved);
    }

    @Transactional
    @CacheEvict(value = { "products_variant_groups_v2", "variant_options" }, allEntries = true)
    public VariantOptionDto updateVariantOption(UUID id, VariantOption option) {
        VariantOption existing = variantOptionRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Variant Option not found"));

        validateOwnership(existing.getClientId(), existing.getOrgId(), "Variant Option");

        if (existing.isActive() && !option.isActive()) {
            if (productRepository.existsByVariantPricings_VariantOption_IdAndIsActiveTrue(id)) {
                throw new BusinessException(
                        "Cannot deactivate variant option because it is currently used by active products");
            }
        }

        existing.setName(option.getName());
        existing.setAdditionalPrice(option.getAdditionalPrice());
        existing.setActive(option.isActive());
        VariantOption saved = variantOptionRepository.save(existing);
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return mapVariantOptionToDto(saved);
    }

    @Transactional
    @CacheEvict(value = { "products_variant_groups_v2", "variant_options" }, allEntries = true)
    public void deleteVariantOption(UUID id) {
        VariantOption option = variantOptionRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Variant Option not found"));

        validateOwnership(option.getClientId(), option.getOrgId(), "Variant Option");

        option.setActive(false);
        variantOptionRepository.save(option);
        invalidatePosProducts(option.getClientId(), option.getOrgId());
    }

    // --- Product Methods ---

    @Transactional(readOnly = true)
    // @Cacheable(value = "products_list_v4", key =
    // "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' +
    // T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public List<ProductListDto> getProducts() {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        boolean includeImages = isMenuImagesEnabled();

        System.out
                .println("===> [DEBUG] ProductService: Fetching products for Client: " + clientId + " | Org: " + orgId
                        + " | includeImages: " + includeImages);
        List<Product> products = productRepository.findByClientIdAndOrgIdOrGlobal(clientId, orgId);
        System.out.println("===> [DEBUG] ProductService: Repository returned " + products.size() + " products");

        return products.stream()
                .map(p -> mapToDto(p, includeImages))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<ProductListDto> getProductsPaginated(int page, int size, String search, UUID categoryId, String status) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        boolean includeImages = isMenuImagesEnabled();

        Boolean isActive = null;
        if ("ACTIVE".equalsIgnoreCase(status)) {
            isActive = true;
        } else if ("INACTIVE".equalsIgnoreCase(status)) {
            isActive = false;
        }

        String sanitizedSearch = (search != null && !search.trim().isEmpty()) ? search.trim().toLowerCase() : null;

        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(
                Math.max(0, page),
                Math.min(Math.max(1, size), 200),
                org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.ASC, "name")
        );

        org.springframework.data.domain.Page<Product> productPage;
        if (sanitizedSearch != null) {
            String pattern = "%" + sanitizedSearch + "%";
            productPage = productRepository.findFilteredWithSearch(
                    clientId, orgId, categoryId, isActive, pattern, pageable);
        } else {
            productPage = productRepository.findFiltered(
                    clientId, orgId, categoryId, isActive, pageable);
        }

        return productPage.map(p -> mapToDto(p, includeImages));
    }

    @Transactional(readOnly = true)
    public List<ProductListDto> getProductsChangedSince(Instant since) {
        if (since == null) {
            return getProducts();
        }
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        boolean includeImages = isMenuImagesEnabled();
        LocalDateTime updatedAfter = LocalDateTime.ofInstant(since, ZoneOffset.UTC);
        return productRepository.findChangedByClientIdAndOrgIdOrGlobal(clientId, orgId, updatedAfter)
                .stream()
                .map(p -> mapToDto(p, includeImages))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<Category> getCategoriesChangedSince(Instant since) {
        if (since == null) {
            return getCategories();
        }
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        LocalDateTime updatedAfter = LocalDateTime.ofInstant(since, ZoneOffset.UTC);
        return categoryRepository.findChangedByClientIdAndOrgIdOrGlobal(clientId, orgId, updatedAfter);
    }

    @Transactional(readOnly = true)
    public List<Uom> getUomsChangedSince(Instant since) {
        if (since == null) {
            return getUoms();
        }
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        LocalDateTime updatedAfter = LocalDateTime.ofInstant(since, ZoneOffset.UTC);
        return uomRepository.findChangedByClientIdAndOrgIdOrGlobal(clientId, orgId, updatedAfter);
    }

    @Transactional(readOnly = true)
    public ProductDetailDto getProduct(UUID id) {
        Product product = productRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));

        validateOwnership(product.getClientId(), product.getOrgId(), "Product", false);
        return mapToDetailDto(product);
    }

    @Transactional(readOnly = true)
    public ProductDetailDto getProductByBarcode(String barcode) {
        if (barcode == null || barcode.trim().isEmpty()) {
            throw new BusinessException("Barcode is required");
        }
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();
        Product product = productRepository.findByBarcodeAndClientIdAndOrgIdOrGlobal(barcode.trim(), clientId, orgId)
                .orElseThrow(() -> new ResourceNotFoundException("Product with barcode '" + barcode + "' not found"));
        return mapToDetailDto(product);
    }

    private ProductListDto mapToDto(Product product, boolean includeImages) {
        try {
            return ProductListDto.builder()
                    .id(product.getId())
                    .orgId(product.getOrgId())
                    .isClientWise(product.getOrgId() == null || new UUID(0L, 0L).equals(product.getOrgId()))
                    .name(product.getName())
                    .description(product.getDescription())
                    .price(product.getPrice())
                    .costPrice(product.getCostPrice())
                    .mrp(product.getMrp())
                    .isAvailable(product.isAvailable())
                    .isDeliveryVisible(product.isDeliveryVisible())
                    .hiddenChannels(hiddenChannelNames(product))
                    .imageUrl(includeImages ? product.getImageUrl() : null)
                    .categoryId(product.getCategory() != null ? product.getCategory().getId() : null)
                    .categoryName(product.getCategory() != null ? product.getCategory().getName() : null)
                    .categoryActive(product.getCategory() != null ? product.getCategory().isActive() : null)
                    .uomId(product.getUom() != null ? product.getUom().getId() : null)
                    .uomName(product.getUom() != null ? product.getUom().getName() : null)
                    .uomPrecision(product.getUom() != null ? product.getUom().getUomPrecision() : 0)
                    .productCode(product.getProductCode())
                    .barcode(product.getBarcode())
                    .taxRate(product.getTaxRate())
                    .purchaseTaxRate(product.getPurchaseTaxRate())
                    .taxCode(product.getTaxCode())
                    .isActive(product.isActive())
                    .isPackagedGood(product.isPackagedGood())
                    .isIngredient(product.isIngredient())
                    .isVariablePrice(product.isVariablePrice())
                    .productType(product.getProductType())
                    .hasVariants(product.getVariantMappings() != null && !product.getVariantMappings().isEmpty())
                    .variantCount(product.getVariantMappings() != null ? product.getVariantMappings().size() : 0)
                    .hasUpsells(product.getUpsells() != null && !product.getUpsells().isEmpty())
                    .upsellCount(product.getUpsells() != null ? product.getUpsells().size() : 0)
                    .hasIngredients(product.getRecipeLines() != null && !product.getRecipeLines().isEmpty())
                    .defaultPricelistId(
                            product.getDefaultPricelist() != null ? product.getDefaultPricelist().getId() : null)
                    .defaultPricelistName(
                            product.getDefaultPricelist() != null ? product.getDefaultPricelist().getName() : null)
                    .build();
        } catch (Exception e) {
            System.err.println("===> [ERROR] mapToDto failed for product: " + product.getId() + " - " + e.getMessage());
            e.printStackTrace();
            throw e;
        }
    }

    private ProductDetailDto mapToDetailDto(Product product) {
        ProductDetailDto.CategorySummary category = product.getCategory() == null
                ? null
                : ProductDetailDto.CategorySummary.builder()
                        .id(product.getCategory().getId())
                        .name(product.getCategory().getName())
                        .build();

        ProductDetailDto.UomSummary uom = product.getUom() == null
                ? null
                : ProductDetailDto.UomSummary.builder()
                        .id(product.getUom().getId())
                        .name(product.getUom().getName())
                        .shortName(product.getUom().getShortName())
                        .uomPrecision(product.getUom().getUomPrecision())
                        .build();

        List<ProductDetailDto.VariantMappingDto> mappings = product.getVariantMappings() == null
                ? List.of()
                : product.getVariantMappings().stream()
                        .map(mapping -> ProductDetailDto.VariantMappingDto.builder()
                                .id(mapping.getId())
                                .isRequired(mapping.isRequired())
                                .variantGroup(mapping.getVariantGroup() == null ? null
                                        : mapVariantGroupToDto(mapping.getVariantGroup()))
                                .build())
                        .collect(Collectors.toList());

        List<ProductDetailDto.VariantPricingDto> pricings = product.getVariantPricings() == null
                ? List.of()
                : product.getVariantPricings().stream()
                        .sorted(java.util.Comparator.comparing(
                                pricing -> pricing.getCreatedAt() != null ? pricing.getCreatedAt() : java.time.LocalDateTime.MIN))
                        .map(pricing -> ProductDetailDto.VariantPricingDto.builder()
                                .id(pricing.getId())
                                .overridePrice(pricing.getOverridePrice())
                                .costPrice(pricing.getCostPrice())
                                .isAvailable(pricing.isAvailable())
                                .variantOption(pricing.getVariantOption() == null ? null
                                        : mapVariantOptionToDto(pricing.getVariantOption()))
                                .build())
                        .collect(Collectors.toList());

        List<ProductDetailDto.UpsellDto> upsells = product.getUpsells() == null
                ? List.of()
                : product.getUpsells().stream()
                        .map(upsell -> ProductDetailDto.UpsellDto.builder()
                                .id(upsell.getId())
                                .isActive(upsell.isActive())
                                .upsellProduct(upsell.getUpsellProduct() == null ? null
                                        : ProductDetailDto.ProductSummary.builder()
                                                .id(upsell.getUpsellProduct().getId())
                                                .name(upsell.getUpsellProduct().getName())
                                                .price(upsell.getUpsellProduct().getPrice())
                                                .hiddenChannels(hiddenChannelNames(upsell.getUpsellProduct()))
                                                .build())
                                .build())
                        .collect(Collectors.toList());

        List<ProductDetailDto.RecipeDto> recipeLines = product.getRecipeLines() == null
                ? List.of()
                : product.getRecipeLines().stream()
                        .map(recipe -> ProductDetailDto.RecipeDto.builder()
                                .id(recipe.getId())
                                .ingredientId(recipe.getIngredient() != null ? recipe.getIngredient().getId() : null)
                                .ingredientName(
                                        recipe.getIngredient() != null ? recipe.getIngredient().getName() : null)
                                .variantOptionId(recipe.getVariantOption() != null ? recipe.getVariantOption().getId() : null)
                                .variantOptionName(recipe.getVariantOption() != null ? recipe.getVariantOption().getName() : null)
                                .quantity(recipe.getQuantity())
                                .uomName(recipe.getIngredient() != null && recipe.getIngredient().getUom() != null
                                        ? recipe.getIngredient().getUom().getName()
                                        : null)
                                .isActive(recipe.isActive())
                                .build())
                        .collect(Collectors.toList());

        return ProductDetailDto.builder()
                .id(product.getId())
                .clientId(product.getClientId())
                .orgId(product.getOrgId())
                .isClientWise(product.getOrgId() == null || new UUID(0L, 0L).equals(product.getOrgId()))
                .name(product.getName())
                .description(product.getDescription())
                .price(product.getPrice())
                .isAvailable(product.isAvailable())
                .isDeliveryVisible(product.isDeliveryVisible())
                .hiddenChannels(hiddenChannelNames(product))
                .imageUrl(product.getImageUrl())
                .productType(product.getProductType())
                .isVariant(product.isVariant())
                .isPackagedGood(product.isPackagedGood())
                .isIngredient(product.isIngredient())
                .isVariablePrice(product.isVariablePrice())
                .productCode(product.getProductCode())
                .taxRate(product.getTaxRate())
                .purchaseTaxRate(product.getPurchaseTaxRate())
                .taxCode(product.getTaxCode())
                .mrp(product.getMrp())
                .costPrice(product.getCostPrice())
                .barcode(product.getBarcode())
                .minStockLevel(product.getMinStockLevel())
                .kdsStation(product.getKdsStation())
                .isActive(product.isActive())
                .category(category)
                .uom(uom)
                .variantMappings(mappings)
                .variantPricings(pricings)
                .upsells(upsells)
                .recipeLines(recipeLines)
                .build();
    }

    private VariantGroupDto mapVariantGroupToDto(VariantGroup group) {
        List<VariantOptionDto> options = group.getOptions() == null
                ? List.of()
                : group.getOptions().stream()
                        .sorted(java.util.Comparator.comparing(
                                option -> option.getCreatedAt() != null ? option.getCreatedAt() : java.time.LocalDateTime.MIN))
                        .map(option -> mapVariantOptionToDto(option, group.getId()))
                        .collect(Collectors.toList());

        return VariantGroupDto.builder()
                .id(group.getId())
                .name(group.getName())
                .isActive(group.isActive())
                .options(options)
                .build();
    }

    private VariantOptionDto mapVariantOptionToDto(VariantOption option) {
        UUID groupId = option.getGroup() != null ? option.getGroup().getId() : null;
        return mapVariantOptionToDto(option, groupId);
    }

    private VariantOptionDto mapVariantOptionToDto(VariantOption option, UUID groupId) {
        return VariantOptionDto.builder()
                .id(option.getId())
                .groupId(groupId)
                .name(option.getName())
                .additionalPrice(option.getAdditionalPrice())
                .isActive(option.isActive())
                .build();
    }

    @Transactional
    @CacheEvict(value = { "products_list_v4", "products_list_v3", "products_list_v2" }, key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public Product createProduct(Product product) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();

        // Mandatory Field Validation
        if (product.getName() == null || product.getName().trim().isEmpty()) {
            throw new BusinessException("Product name is required");
        }
        if (product.getPrice() == null) {
            if (product.isIngredient() || product.isVariant() || product.isVariablePrice()) {
                product.setPrice(java.math.BigDecimal.ZERO);
            } else {
                throw new BusinessException("Product price is required");
            }
        }
        if (!product.isIngredient() && !product.isVariant() && !product.isVariablePrice() && product.getPrice().compareTo(java.math.BigDecimal.ZERO) < 0) {
            throw new BusinessException("Product price cannot be negative");
        }

        if (product.getCategory() == null || product.getCategory().getId() == null) {
            throw new BusinessException("Product category is required");
        }

        // Nullify empty codes
        if (product.getProductCode() != null && product.getProductCode().trim().isEmpty()) {
            product.setProductCode(null);
        }

        boolean isClientWise = Boolean.TRUE.equals(product.getIsClientWise());
        if (isClientWise && !SecurityUtils.isSuperAdmin() && orgId != null) {
            throw new BusinessException("Access denied: Branch users cannot create client-level products");
        }
        UUID effectiveOrgId = isClientWise ? null : (product.getOrgId() != null ? product.getOrgId() : orgId);

        // Deep Validation
        validateProductIntegrity(product, clientId, effectiveOrgId != null ? effectiveOrgId : orgId);

        // Duplicate Name Check (case-insensitive)
        if (productRepository.existsByNameAndClientIdAndOrgIdOrGlobalAndIdNot(product.getName().trim(), clientId, effectiveOrgId,
                null)) {
            throw new BusinessException("Product with this name already exists");
        }

        // Duplicate Code Check (case-insensitive)
        if (product.getProductCode() != null && productRepository
                .existsByProductCodeAndClientIdAndOrgIdOrGlobalAndIdNot(product.getProductCode().trim(), clientId,
                        effectiveOrgId, null)) {
            throw new BusinessException("Product with this code already exists");
        }

        product.setClientId(clientId);
        product.setOrgId(effectiveOrgId);

        setProductRelationships(product, clientId, effectiveOrgId);
        applyHiddenChannels(product, product);

        Product saved = productRepository.save(product);
        saved.setIsClientWise(saved.getOrgId() == null);
        // Responses report the stored channels, not the raw request list.
        saved.setRequestedHiddenChannels(hiddenChannelNames(saved));
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return saved;
    }

    /**
     * Resolves hidden channels from the request (new field wins, else legacy isDeliveryVisible) onto
     * {@code target} and keeps the legacy is_delivery_visible column in sync.
     */
    private static List<String> hiddenChannelNames(Product product) {
        return product.getHiddenChannelSet().stream().map(Enum::name).collect(Collectors.toList());
    }

    private static void applyHiddenChannels(Product target, Product request) {
        Set<ProductChannel> hidden = ProductChannelPolicy.resolve(target.getHiddenChannelSet(),
                request.getRequestedHiddenChannels(), request.isDeliveryVisible());
        target.setHiddenChannelSet(hidden);
        target.setDeliveryVisible(!hidden.contains(ProductChannel.DELIVERY));
    }

    private void setProductRelationships(Product product, UUID clientId, UUID orgId) {
        if (product.getVariantMappings() != null) {
            product.getVariantMappings().forEach(vm -> {
                if (vm.getVariantGroup() != null && vm.getVariantGroup().getId() != null) {
                    VariantGroup group = variantGroupRepository.findById(vm.getVariantGroup().getId())
                            .orElseThrow(() -> new ResourceNotFoundException("Variant Group not found"));
                    validateOwnership(group.getClientId(), group.getOrgId(), "Variant Group", false);
                    vm.setVariantGroup(group);
                }
                vm.setProduct(product);
                vm.setClientId(clientId);
                vm.setOrgId(orgId);
            });
        }
        if (product.getVariantPricings() != null) {
            product.getVariantPricings().forEach(vp -> {
                if (vp.getVariantOption() != null && vp.getVariantOption().getId() != null) {
                    VariantOption option = variantOptionRepository.findById(vp.getVariantOption().getId())
                            .orElseThrow(() -> new ResourceNotFoundException("Variant Option not found"));
                    validateOwnership(option.getClientId(), option.getOrgId(), "Variant Option", false);
                    vp.setVariantOption(option);
                }
                vp.setProduct(product);
                vp.setClientId(clientId);
                vp.setOrgId(orgId);
            });
        }
        if (product.getUpsells() != null) {
            product.getUpsells().forEach(upsell -> {
                // Circular Check
                if (product.getId() != null && upsell.getUpsellProduct() != null
                        && product.getId().equals(upsell.getUpsellProduct().getId())) {
                    throw new BusinessException("A product cannot be an upsell to itself");
                }
                upsell.setParentProduct(product);
                upsell.setClientId(clientId);
                upsell.setOrgId(orgId);
            });
        }
        if (product.getDefaultPricelist() != null) {
            if (product.getDefaultPricelist().getId() == null) {
                product.setDefaultPricelist(null);
            } else {
                product.setDefaultPricelist(pricelistRepository.findById(product.getDefaultPricelist().getId()).orElse(null));
            }
        }
        if (product.getCategory() != null) {
            if (product.getCategory().getId() == null) {
                product.setCategory(null);
            } else {
                product.setCategory(categoryRepository.findById(product.getCategory().getId()).orElse(null));
            }
        }
        if (product.getUom() != null) {
            if (product.getUom().getId() == null) {
                product.setUom(null);
            } else {
                product.setUom(uomRepository.findById(product.getUom().getId()).orElse(null));
            }
        }
        if (product.getUom() == null) {
            product.setUom(findDefaultUom(clientId, orgId));
        }
        if (product.getPricelistProducts() != null) {
            product.getPricelistProducts().removeIf(pp -> pp == null || (pp.getPricelist() == null && pp.getPricelistId() == null));
            product.getPricelistProducts().forEach(pp -> {
                if (pp.getPricelist() == null && pp.getPricelistId() != null) {
                    pp.setPricelist(pricelistRepository.findById(pp.getPricelistId()).orElse(null));
                } else if (pp.getPricelist() != null && pp.getPricelist().getId() != null) {
                    pp.setPricelist(pricelistRepository.findById(pp.getPricelist().getId()).orElse(null));
                }
                pp.setProduct(product);
                pp.setClientId(clientId);
                pp.setOrgId(orgId);
            });
            product.getPricelistProducts().removeIf(pp -> pp.getPricelist() == null);
        }
        if (product.getRecipeLines() != null) {
            java.util.Set<String> addedCompositeKeys = new java.util.HashSet<>();
            java.util.List<ProductRecipe> validRecipes = new java.util.ArrayList<>();
            product.getRecipeLines().forEach(recipe -> {
                if (product.getId() != null && recipe.getIngredient() != null
                        && product.getId().equals(recipe.getIngredient().getId())) {
                    throw new BusinessException("A product cannot be an ingredient of itself");
                }
                if (recipe.getIngredient() != null && recipe.getIngredient().getId() != null) {
                    UUID ingId = recipe.getIngredient().getId();

                    // Resolve variant option if present
                    VariantOption resolvedVariantOption = null;
                    String voKey = "base";
                    if (recipe.getVariantOption() != null && recipe.getVariantOption().getId() != null) {
                        resolvedVariantOption = resolveVariantOptionReference(recipe.getVariantOption());
                        voKey = resolvedVariantOption.getId().toString();
                    }

                    String compositeKey = ingId + "|" + voKey;
                    if (addedCompositeKeys.contains(compositeKey)) return;
                    addedCompositeKeys.add(compositeKey);

                    Product ingredientProduct = productRepository.findById(ingId).orElse(null);
                    if (ingredientProduct != null) {
                        if (!ingredientProduct.isIngredient()) {
                            ingredientProduct.setIngredient(true);
                            productRepository.save(ingredientProduct);
                        }
                        recipe.setIngredient(ingredientProduct);
                    }
                    recipe.setVariantOption(resolvedVariantOption);
                }
                if (recipe.getQuantity() == null || recipe.getQuantity().compareTo(java.math.BigDecimal.ZERO) <= 0) {
                    recipe.setQuantity(java.math.BigDecimal.ONE);
                }
                recipe.setProduct(product);
                recipe.setClientId(clientId);
                recipe.setOrgId(orgId);
                validRecipes.add(recipe);
            });
            product.setRecipeLines(validRecipes);
        }

    }

    @Transactional
    @CacheEvict(value = { "products_list_v4", "products_list_v3", "products_list_v2" }, key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public List<Product> bulkCreateProducts(List<Product> products) {
        UUID clientId = TenantContext.getCurrentTenant();
        UUID orgId = TenantContext.getCurrentOrg();

        java.util.Set<String> batchCodes = new java.util.HashSet<>();

        // Optimization: Pre-fetch everything for validation
        java.util.Set<UUID> validCategoryIds = categoryRepository.findByClientIdAndOrgIdOrGlobal(clientId, orgId)
                .stream().map(c -> c.getId()).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        java.util.Set<UUID> validUomIds = uomRepository.findByClientIdAndOrgIdOrGlobal(clientId, orgId)
                .stream().map(u -> u.getId()).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<String, Category> categoryNameMap = new java.util.HashMap<>();
        for (Category c : categoryRepository.findByClientIdAndOrgIdOrGlobal(clientId, orgId)) {
            if (c.getName() != null && !c.getName().isBlank()) {
                categoryNameMap.putIfAbsent(c.getName().trim().toLowerCase(), c);
            }
        }
        Map<String, Uom> uomNameMap = new java.util.HashMap<>();
        for (Uom u : uomRepository.findByClientIdAndOrgIdOrGlobal(clientId, orgId)) {
            if (u.getName() != null && !u.getName().isBlank()) {
                uomNameMap.putIfAbsent(u.getName().trim().toLowerCase(), u);
            }
            if (u.getShortName() != null && !u.getShortName().isBlank()) {
                uomNameMap.putIfAbsent(u.getShortName().trim().toLowerCase(), u);
            }
        }

        // Same rule as createProduct: only one active product per name in scope.
        // A row whose name already exists (in the database or earlier in this batch) reuses that product
        // instead of creating a duplicate, e.g. when the AI bill scanner submits an item it failed to match.
        Map<String, Map<String, Product>> activeByNameForScope = new java.util.HashMap<>();
        Map<String, Product> batchByName = new java.util.HashMap<>();
        List<Product> result = new java.util.ArrayList<>(products.size());
        List<Product> toCreate = new java.util.ArrayList<>();

        for (Product product : products) {
            boolean isClientWise = Boolean.TRUE.equals(product.getIsClientWise());
            UUID effectiveOrgId = isClientWise ? null : (product.getOrgId() != null ? product.getOrgId() : orgId);

            String nameKey = productNameKey(product.getName());
            if (nameKey != null) {
                String scopeKey = String.valueOf(effectiveOrgId);
                Product existing = activeByNameForScope
                        .computeIfAbsent(scopeKey, k -> activeProductsByName(clientId, effectiveOrgId))
                        .get(nameKey);
                if (existing == null) {
                    existing = batchByName.get(scopeKey + "|" + nameKey);
                }
                if (existing != null) {
                    result.add(existing);
                    continue;
                }
                batchByName.put(scopeKey + "|" + nameKey, product);
            }

            // Batch Duplicate Check
            if (product.getProductCode() != null) {
                if (batchCodes.contains(product.getProductCode())) {
                    throw new BusinessException("Duplicate product code in batch: " + product.getProductCode());
                }
                if (productRepository.existsByProductCodeAndClientIdAndOrgIdOrGlobal(product.getProductCode(), clientId,
                        effectiveOrgId)) {
                    throw new BusinessException("Product code already exists in DB: " + product.getProductCode());
                }
                batchCodes.add(product.getProductCode());
            }

            product.setClientId(clientId);
            product.setOrgId(effectiveOrgId);
            product.setProductType(normalizeProductType(product));

            // Resolve category efficiently (by name or by ID) before setting relationships
            if (product.getCategory() != null && product.getCategory().getId() == null
                    && product.getCategory().getName() != null && !product.getCategory().getName().isBlank()) {
                String catName = product.getCategory().getName().trim();
                Category category = categoryNameMap.get(catName.toLowerCase());
                if (category == null) {
                    category = new Category();
                    category.setName(catName);
                    category.setClientId(clientId);
                    category.setOrgId(effectiveOrgId);
                    category = categoryRepository.save(category);
                    categoryNameMap.put(catName.toLowerCase(), category);
                    validCategoryIds.add(category.getId());
                }
                product.setCategory(category);
            }

            // Resolve UOM efficiently (by name, shortName, or by ID) before setting relationships
            if (product.getUom() != null && product.getUom().getId() == null
                    && product.getUom().getName() != null && !product.getUom().getName().isBlank()) {
                String uomRawName = product.getUom().getName().trim();
                Uom uom = uomNameMap.get(uomRawName.toLowerCase());
                if (uom == null) {
                    uom = new Uom();
                    uom.setName(uomRawName);
                    uom.setShortName(product.getUom().getShortName() != null && !product.getUom().getShortName().isBlank()
                            ? product.getUom().getShortName().trim()
                            : uomRawName);
                    uom.setClientId(clientId);
                    uom.setOrgId(effectiveOrgId);
                    uom.setActive(true);
                    uom.setDefault(false);
                    uom = uomRepository.save(uom);
                    uomNameMap.put(uomRawName.toLowerCase(), uom);
                    if (uom.getShortName() != null && !uom.getShortName().isBlank()) {
                        uomNameMap.put(uom.getShortName().toLowerCase(), uom);
                    }
                    validUomIds.add(uom.getId());
                }
                product.setUom(uom);
            }

            // Perform integrity check against pre-fetched sets for O(1) speed
            validateProductIntegrityOptimized(product, clientId, effectiveOrgId != null ? effectiveOrgId : orgId, validCategoryIds, validUomIds);

            setProductRelationships(product, clientId, effectiveOrgId);
            applyHiddenChannels(product, product);
            toCreate.add(product);
            result.add(product);
        }
        if (!toCreate.isEmpty()) {
            @SuppressWarnings("null")
            List<Product> savedProducts = productRepository.saveAll(toCreate);
            // saveAll may return new instances; swap them into the ordered result
            Map<Product, Product> savedByInput = new java.util.IdentityHashMap<>();
            for (int i = 0; i < toCreate.size() && i < savedProducts.size(); i++) {
                savedByInput.put(toCreate.get(i), savedProducts.get(i));
            }
            result.replaceAll(p -> savedByInput.getOrDefault(p, p));
            invalidatePosProducts(clientId, orgId);
        }
        result.forEach(p -> p.setIsClientWise(p.getOrgId() == null));
        return result;
    }

    /**
     * Ingredient status lives only in the isIngredient flag. Older bill-scanner imports stored
     * productType "INGREDIENT" (or "PRODUCT") instead of a food type, which kept a product listed as an ingredient
     * after its toggle was switched off. Such values are replaced with the default food type, VEG.
     */
    static String normalizeProductType(Product product) {
        String type = product.getProductType();
        boolean legacyIngredientType = type != null
                && ("INGREDIENT".equalsIgnoreCase(type.trim()) || "PRODUCT".equalsIgnoreCase(type.trim()));
        if (legacyIngredientType) {
            return "VEG";
        }
        return type;
    }

    /** Case-insensitive, whitespace-normalised product name, or null when blank. */
    private static String productNameKey(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        return name.trim().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }

    /** Active products visible in the given scope (org, client-wide and global), keyed by normalised name. */
    private Map<String, Product> activeProductsByName(UUID clientId, UUID scopeOrgId) {
        Map<String, Product> byName = new java.util.HashMap<>();
        for (Product p : productRepository.findByClientIdAndOrgIdOrGlobal(clientId, scopeOrgId)) {
            String key = productNameKey(p.getName());
            if (key != null && p.isActive()) {
                byName.putIfAbsent(key, p);
            }
        }
        return byName;
    }

    @Transactional
    @CacheEvict(value = { "products_list_v4", "products_list_v3", "products_list_v2" }, key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public Product updateProduct(UUID id, Product product) {
        Product existing = productRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));

        validateOwnership(existing.getClientId(), existing.getOrgId(), "Product");

        // Mandatory Field Validation
        if (product.getName() == null || product.getName().trim().isEmpty()) {
            throw new BusinessException("Product name is required");
        }
        if (product.getPrice() == null) {
            if (product.isIngredient() || product.isVariant() || product.isVariablePrice()) {
                product.setPrice(java.math.BigDecimal.ZERO);
            } else {
                throw new BusinessException("Product price is required");
            }
        }
        if (!product.isIngredient() && !product.isVariant() && !product.isVariablePrice() && product.getPrice().compareTo(java.math.BigDecimal.ZERO) < 0) {
            throw new BusinessException("Product price cannot be negative");
        }

        if (product.getCategory() == null || product.getCategory().getId() == null) {
            throw new BusinessException("Product category is required");
        }

        UUID clientId = TenantContext.getCurrentTenant() != null ? TenantContext.getCurrentTenant() : existing.getClientId();
        UUID currentOrgId = TenantContext.getCurrentOrg();

        UUID targetOrgId = existing.getOrgId();
        if (product.getIsClientWise() != null) {
            if (Boolean.TRUE.equals(product.getIsClientWise()) && !SecurityUtils.isSuperAdmin() && currentOrgId != null) {
                throw new BusinessException("Access denied: Branch users cannot convert products to client-level products");
            }
            targetOrgId = Boolean.TRUE.equals(product.getIsClientWise()) ? null : (product.getOrgId() != null ? product.getOrgId() : currentOrgId);
        } else if (product.getOrgId() != null) {
            targetOrgId = product.getOrgId();
        }
        existing.setOrgId(targetOrgId);
        final UUID finalOrgId = targetOrgId;

        UUID effectiveOrgForValidation = targetOrgId != null ? targetOrgId : currentOrgId;
        validateProductIntegrity(product, clientId, effectiveOrgForValidation);

        // Duplicate Name Check (case-insensitive, excluding current product)
        if (productRepository.existsByNameAndClientIdAndOrgIdOrGlobalAndIdNot(product.getName().trim(), clientId, targetOrgId,
                id)) {
            throw new BusinessException("Product with this name already exists");
        }

        existing.setName(product.getName());
        existing.setDescription(product.getDescription());
        existing.setPrice(product.getPrice());
        existing.setAvailable(product.isAvailable());
        existing.setImageUrl(product.getImageUrl());
        existing.setActive(product.isActive());
        // Ingredients are never orderable, so their stored channels are left untouched.
        if (!product.isIngredient()) {
            applyHiddenChannels(existing, product);
        }

        // ERP Fields
        existing.setProductType(normalizeProductType(product));
        existing.setVariant(product.isVariant());
        existing.setPackagedGood(product.isPackagedGood());
        existing.setIngredient(product.isIngredient());
        existing.setVariablePrice(product.isVariablePrice());

        String newCode = product.getProductCode() != null && product.getProductCode().trim().isEmpty() ? null
                : product.getProductCode();
        if (newCode != null && productRepository.existsByProductCodeAndClientIdAndOrgIdOrGlobalAndIdNot(newCode.trim(),
                clientId, targetOrgId, id)) {
            throw new BusinessException("Product with this code already exists");
        }
        existing.setProductCode(newCode);

        existing.setTaxRate(product.getTaxRate());
        existing.setPurchaseTaxRate(product.getPurchaseTaxRate());
        existing.setTaxCode(product.getTaxCode());
        existing.setMrp(product.getMrp());
        existing.setCostPrice(product.getCostPrice());
        existing.setBarcode(product.getBarcode());
        existing.setMinStockLevel(product.getMinStockLevel());
        existing.setKdsStation(product.getKdsStation());

        existing.setCategory(resolveCategoryReference(product.getCategory(), clientId, effectiveOrgForValidation));
        existing.setUom(resolveUomReference(product.getUom(), clientId, effectiveOrgForValidation));
        if (product.getDefaultPricelist() != null && product.getDefaultPricelist().getId() != null) {
            existing.setDefaultPricelist(pricelistRepository.findById(product.getDefaultPricelist().getId()).orElse(null));
        } else {
            existing.setDefaultPricelist(null);
        }

        // Update Mappings

        if (existing.getVariantMappings() == null) {
            existing.setVariantMappings(new java.util.ArrayList<>());
        } else {
            existing.getVariantMappings().clear();
        }
        if (product.getVariantMappings() != null) {
            product.getVariantMappings().forEach(vm -> {
                vm.setId(null);
                vm.setVariantGroup(resolveVariantGroupReference(vm.getVariantGroup()));
                vm.setProduct(existing);
                vm.setClientId(clientId);
                vm.setOrgId(finalOrgId);
            });
            existing.getVariantMappings().addAll(product.getVariantMappings());
        }

        // Update Pricings
        if (existing.getVariantPricings() == null) {
            existing.setVariantPricings(new java.util.ArrayList<>());
        } else {

            existing.getVariantPricings().clear();
        }
        if (product.getVariantPricings() != null) {
            product.getVariantPricings().forEach(vp -> {
                vp.setId(null);
                vp.setVariantOption(resolveVariantOptionReference(vp.getVariantOption()));
                vp.setProduct(existing);
                vp.setClientId(clientId);
                vp.setOrgId(finalOrgId);
            });
            existing.getVariantPricings().addAll(product.getVariantPricings());
        }

        // Update Upsells
        if (existing.getUpsells() == null) {
            existing.setUpsells(new java.util.ArrayList<>());
        } else {
            existing.getUpsells().clear();
        }
        if (product.getUpsells() != null) {
            product.getUpsells().forEach(upsell -> {
                upsell.setId(null);
                if (existing.getId() != null && upsell.getUpsellProduct() != null
                        && existing.getId().equals(upsell.getUpsellProduct().getId())) {
                    throw new BusinessException("A product cannot be an upsell to itself");
                }
                if (upsell.getUpsellProduct() != null && upsell.getUpsellProduct().getId() != null) {
                    Product upsellProduct = productRepository.findById(upsell.getUpsellProduct().getId())
                            .orElseThrow(() -> new ResourceNotFoundException("Upsell product not found"));
                    validateOwnership(upsellProduct.getClientId(), upsellProduct.getOrgId(), "Upsell Product", false);
                    upsell.setUpsellProduct(upsellProduct);
                }
                upsell.setParentProduct(existing);
                upsell.setClientId(clientId);
                upsell.setOrgId(finalOrgId);
            });
            existing.getUpsells().addAll(product.getUpsells());
        }

        // Update Pricelist Products
        if (existing.getPricelistProducts() == null) {
            existing.setPricelistProducts(new java.util.ArrayList<>());
        } else {
            existing.getPricelistProducts().clear();
        }
        if (product.getPricelistProducts() != null) {
            product.getPricelistProducts().forEach(pp -> {
                pp.setId(null);
                pp.setProduct(existing);
                pp.setClientId(clientId);
                pp.setOrgId(finalOrgId);
                if (pp.getPricelist() == null && pp.getPricelistId() != null) {
                    pp.setPricelist(pricelistRepository.findById(pp.getPricelistId()).orElse(null));
                } else if (pp.getPricelist() != null && pp.getPricelist().getId() != null) {
                    pp.setPricelist(pricelistRepository.findById(pp.getPricelist().getId()).orElse(null));
                }
            });
            product.getPricelistProducts().removeIf(pp -> pp.getPricelist() == null);
            existing.getPricelistProducts().addAll(product.getPricelistProducts());
        }

        // Update Recipe Lines (variant-aware: composite key = ingredientId + variantOptionId)
        if (existing.getRecipeLines() == null) {
            existing.setRecipeLines(new java.util.ArrayList<>());
        }

        if (product.getRecipeLines() == null || product.getRecipeLines().isEmpty()) {
            existing.getRecipeLines().clear();
        } else {
            // Build lookup map with composite key: ingredientId + "|" + variantOptionId (or "base")
            java.util.Map<String, ProductRecipe> existingByCompositeKey = new java.util.HashMap<>();
            java.util.Set<String> previouslyActiveKeys = new java.util.HashSet<>();
            for (ProductRecipe er : existing.getRecipeLines()) {
                if (er.getIngredient() != null && er.getIngredient().getId() != null) {
                    String voKey = er.getVariantOption() != null && er.getVariantOption().getId() != null
                            ? er.getVariantOption().getId().toString() : "base";
                    String key = er.getIngredient().getId() + "|" + voKey;
                    existingByCompositeKey.put(key, er);
                    if (er.isActive()) {
                        previouslyActiveKeys.add(key);
                    }
                }
            }
            // A product with active recipe lines is sold by deducting its ingredients only, so any
            // own stock it already holds (e.g. from a purchase) would never be consumed again.
            // Block newly adding/activating ingredients until that stock is adjusted to zero.
            if (existing.getId() != null) {
                for (ProductRecipe recipe : product.getRecipeLines()) {
                    if (recipe.getIngredient() == null || recipe.getIngredient().getId() == null || !recipe.isActive()) {
                        continue;
                    }
                    String voKey = recipe.getVariantOption() != null && recipe.getVariantOption().getId() != null
                            ? recipe.getVariantOption().getId().toString() : "base";
                    if (!previouslyActiveKeys.contains(recipe.getIngredient().getId() + "|" + voKey)) {
                        if (stockSnapshotRepository.existsByProductIdAndCurrentQuantityGreaterThan(
                                existing.getId(), java.math.BigDecimal.ZERO)) {
                            throw new BusinessException("Cannot add ingredients to '" + existing.getName()
                                    + "' because it has stock on hand. Once ingredients are added, sales deduct"
                                    + " only the ingredients, so this stock would never be used. Adjust the"
                                    + " product's stock to zero first, then add ingredients.");
                        }
                        break;
                    }
                }
            }

            java.util.Set<String> payloadCompositeKeys = new java.util.HashSet<>();
            java.util.List<ProductRecipe> toAdd = new java.util.ArrayList<>();

            for (ProductRecipe recipe : product.getRecipeLines()) {
                if (recipe.getIngredient() == null || recipe.getIngredient().getId() == null) {
                    continue;
                }
                UUID ingId = recipe.getIngredient().getId();
                if (existing.getId() != null && existing.getId().equals(ingId)) {
                    throw new BusinessException("A product cannot be an ingredient of itself");
                }

                // Resolve variant option if present
                VariantOption resolvedVariantOption = null;
                String voKey = "base";
                if (recipe.getVariantOption() != null && recipe.getVariantOption().getId() != null) {
                    resolvedVariantOption = resolveVariantOptionReference(recipe.getVariantOption());
                    voKey = resolvedVariantOption.getId().toString();
                }

                String compositeKey = ingId + "|" + voKey;
                if (payloadCompositeKeys.contains(compositeKey)) {
                    continue; // Skip duplicates within same variant context
                }
                payloadCompositeKeys.add(compositeKey);

                java.math.BigDecimal qty = (recipe.getQuantity() == null || recipe.getQuantity().compareTo(java.math.BigDecimal.ZERO) <= 0)
                        ? java.math.BigDecimal.ONE
                        : recipe.getQuantity();

                Product ingredientProduct = productRepository.findById(ingId)
                        .orElseThrow(() -> new ResourceNotFoundException("Ingredient product not found"));
                validateOwnership(ingredientProduct.getClientId(), ingredientProduct.getOrgId(),
                        "Ingredient Product", false);
                if (!ingredientProduct.isIngredient()) {
                    ingredientProduct.setIngredient(true);
                    productRepository.save(ingredientProduct);
                }

                ProductRecipe existingLine = existingByCompositeKey.get(compositeKey);
                if (existingLine != null) {
                    // Update in-place on managed persistent entity
                    existingLine.setIngredient(ingredientProduct);
                    existingLine.setVariantOption(resolvedVariantOption);
                    existingLine.setQuantity(qty);
                    existingLine.setActive(recipe.isActive());
                    existingLine.setOrgId(finalOrgId);
                } else {
                    // Brand new ingredient line
                    recipe.setId(null);
                    recipe.setIngredient(ingredientProduct);
                    recipe.setVariantOption(resolvedVariantOption);
                    recipe.setQuantity(qty);
                    recipe.setProduct(existing);
                    recipe.setClientId(clientId);
                    recipe.setOrgId(finalOrgId);
                    toAdd.add(recipe);
                }
            }

            // Remove recipe lines that were deleted in the UI
            existing.getRecipeLines().removeIf(er -> {
                if (er.getIngredient() == null || er.getIngredient().getId() == null) return true;
                String voKey = er.getVariantOption() != null && er.getVariantOption().getId() != null
                        ? er.getVariantOption().getId().toString() : "base";
                return !payloadCompositeKeys.contains(er.getIngredient().getId() + "|" + voKey);
            });

            // Add new ingredient lines
            existing.getRecipeLines().addAll(toAdd);
        }



        Product saved = productRepository.save(existing);
        saved.setIsClientWise(saved.getOrgId() == null);
        // Responses report the stored channels, not the raw request list.
        saved.setRequestedHiddenChannels(hiddenChannelNames(saved));
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return saved;
    }

    private Category resolveCategoryReference(Category category, UUID clientId, UUID orgId) {
        if (category == null || (category.getId() == null && category.getName() == null)) {
            return null;
        }

        if (category.getId() != null) {
            Optional<Category> catOpt = categoryRepository.findById(category.getId());
            if (catOpt.isPresent()) {
                Category resolved = catOpt.get();
                if (resolved.getClientId() == null || clientId.equals(resolved.getClientId())) {
                    return resolved;
                }
            }
        }

        if (category.getName() != null && !category.getName().trim().isEmpty()) {
            String catName = category.getName().trim();
            return categoryRepository.findByNameAndClientIdAndOrgIdOrGlobal(catName, clientId, orgId)
                    .orElseGet(() -> {
                        Category newCat = new Category();
                        newCat.setName(catName);
                        newCat.setClientId(clientId);
                        newCat.setOrgId(orgId);
                        newCat.setActive(true);
                        return categoryRepository.save(newCat);
                    });
        }

        throw new BusinessException("Category not found or invalid");
    }

    private void validateUomPrecision(Uom uom) {
        if (uom.getUomPrecision() < 0 || uom.getUomPrecision() > Uom.MAX_PRECISION) {
            throw new BusinessException("UOM precision must be between 0 and " + Uom.MAX_PRECISION + " decimal places");
        }
    }

    private Uom findDefaultUom(UUID clientId, UUID orgId) {
        return uomRepository.findByClientIdAndOrgIdOrGlobalAndIsActiveTrue(clientId, orgId).stream()
                .filter(Uom::isDefault)
                .findFirst()
                .orElse(null);
    }

    private Uom resolveUomReference(Uom uom, UUID clientId, UUID orgId) {
        if (uom == null || (uom.getId() == null && uom.getName() == null)) {
            return findDefaultUom(clientId, orgId);
        }

        if (uom.getId() != null) {
            Optional<Uom> uomOpt = uomRepository.findById(uom.getId());
            if (uomOpt.isPresent()) {
                Uom resolved = uomOpt.get();
                if (resolved.getClientId() == null || clientId.equals(resolved.getClientId())) {
                    return resolved;
                }
            }
        }

        if (uom.getName() != null && !uom.getName().trim().isEmpty()) {
            String uomName = uom.getName().trim();
            return uomRepository.findByNameAndClientIdAndOrgIdOrGlobal(uomName, clientId, orgId)
                    .orElseGet(() -> {
                        Uom newUom = new Uom();
                        newUom.setName(uomName);
                        newUom.setShortName(uom.getShortName() != null ? uom.getShortName() : uomName);
                        newUom.setClientId(clientId);
                        newUom.setOrgId(orgId);
                        newUom.setActive(true);
                        return uomRepository.save(newUom);
                    });
        }

        throw new BusinessException("UOM not found or invalid");
    }

    private VariantGroup resolveVariantGroupReference(VariantGroup group) {
        if (group == null || group.getId() == null) {
            return null;
        }

        VariantGroup resolved = variantGroupRepository.findById(group.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Variant Group not found"));
        if (resolved.getClientId() == null || TenantContext.getCurrentTenant().equals(resolved.getClientId())) {
            return resolved;
        }
        return resolved;
    }

    private VariantOption resolveVariantOptionReference(VariantOption option) {
        if (option == null || option.getId() == null) {
            return null;
        }

        VariantOption resolved = variantOptionRepository.findById(option.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Variant Option not found"));
        if (resolved.getClientId() == null || TenantContext.getCurrentTenant().equals(resolved.getClientId())) {
            return resolved;
        }
        return resolved;
    }

    @Transactional
    @CacheEvict(value = { "products_list_v4", "products_list_v3", "products_list_v2" }, key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public Product updateProductStatus(UUID id, boolean active) {
        Product existing = productRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));

        validateOwnership(existing.getClientId(), existing.getOrgId(), "Product");

        existing.setActive(active);
        existing.setAvailable(active);
        Product saved = productRepository.save(existing);
        saved.setIsClientWise(saved.getOrgId() == null);
        invalidatePosProducts(saved.getClientId(), saved.getOrgId());
        return saved;
    }

    @Transactional
    @CacheEvict(value = { "products_list_v4", "products_list_v3", "products_list_v2" }, key = "T(com.restaurant.pos.common.tenant.TenantContext).getCurrentTenant() + ':' + T(com.restaurant.pos.common.tenant.TenantContext).getCurrentOrg()")
    public void deleteProduct(UUID id) {
        Product existing = productRepository.findById(java.util.Objects.requireNonNull(id))
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));

        validateOwnership(existing.getClientId(), existing.getOrgId(), "Product");

        // Soft delete
        existing.setActive(false);
        productRepository.save(existing);
        invalidatePosProducts(existing.getClientId(), existing.getOrgId());
    }

    private void validateOwnership(UUID ownerClientId, UUID ownerOrgId, String entityName) {
        validateOwnership(ownerClientId, ownerOrgId, entityName, true);
    }

    private void validateOwnership(UUID ownerClientId, UUID ownerOrgId, String entityName, boolean forModification) {
        UUID currentClientId = TenantContext.getCurrentTenant();
        UUID currentOrgId = TenantContext.getCurrentOrg();
        boolean branchSelected = currentOrgId != null && !new UUID(0L, 0L).equals(currentOrgId);

        // Super admins bypass the checks, but a selected branch still limits them to that branch.
        if (SecurityUtils.isSuperAdmin() && !branchSelected) {
            return;
        }

        // 1. Cross-Tenant Check
        if (currentClientId != null && ownerClientId != null && !currentClientId.equals(ownerClientId)) {
            throw new BusinessException("Access denied: " + entityName + " belongs to another tenant");
        }

        // 2. Global Data Protection (Global records have NULL orgId or 00000000-0000-0000-0000-000000000000)
        boolean isGlobal = (ownerOrgId == null || new UUID(0L, 0L).equals(ownerOrgId));
        boolean currentIsBranch = branchSelected;

        if (forModification && isGlobal && currentIsBranch && !SecurityUtils.isSuperAdmin()) {
            // Protect global data from being deleted/updated by org users (super admins may modify it from any branch).
            throw new BusinessException("Access denied: Global " + entityName + " cannot be modified by branch users");
        }

        // 3. Cross-Org Check
        if (!isGlobal && currentIsBranch && !java.util.Objects.equals(currentOrgId, ownerOrgId)) {
            throw new BusinessException("Access denied: " + entityName + " belongs to another organization");
        }
    }

    private UUID effectiveWriteOrgId(UUID ownerOrgId) {
        if (ownerOrgId == null) {
            return null;
        }
        UUID currentOrgId = TenantContext.getCurrentOrg();
        return currentOrgId != null ? currentOrgId : ownerOrgId;
    }

    private void validateProductIntegrity(Product product, UUID clientId, UUID orgId) {
        // Deep Validation for individual create/update
        if (product.getCategory() != null && product.getCategory().getId() != null) {
            Category cat = categoryRepository.findById(java.util.Objects.requireNonNull(product.getCategory().getId()))
                    .orElse(null);
            if (cat != null && cat.getClientId() != null && !clientId.equals(cat.getClientId())) {
                Category resolvedCat = resolveCategoryReference(product.getCategory(), clientId, orgId);
                product.setCategory(resolvedCat);
            } else if (cat != null) {
                validateOwnership(cat.getClientId(), cat.getOrgId(), "Category", false);
            }
        }

        if (product.getUom() != null && product.getUom().getId() != null) {
            Uom uom = uomRepository.findById(java.util.Objects.requireNonNull(product.getUom().getId()))
                    .orElse(null);
            if (uom != null && uom.getClientId() != null && !clientId.equals(uom.getClientId())) {
                Uom resolvedUom = resolveUomReference(product.getUom(), clientId, orgId);
                product.setUom(resolvedUom);
            } else if (uom != null) {
                validateOwnership(uom.getClientId(), uom.getOrgId(), "UOM", false);
            }
        }

        // Upsell Check
        if (product.getUpsells() != null) {
            for (var upsell : product.getUpsells()) {
                if (upsell.getUpsellProduct() != null && upsell.getUpsellProduct().getId() != null) {
                    Product upProduct = productRepository
                            .findById(java.util.Objects.requireNonNull(upsell.getUpsellProduct().getId()))
                            .orElse(null);
                    if (upProduct != null && upProduct.getClientId() != null && clientId.equals(upProduct.getClientId())) {
                        validateOwnership(upProduct.getClientId(), upProduct.getOrgId(), "Upsell Product", false);
                    }
                }
            }
        }
    }

    private void validateProductIntegrityOptimized(Product product, UUID clientId, UUID orgId,
            java.util.Set<UUID> validCats, java.util.Set<UUID> validUoms) {
        if (product.getCategory() != null && product.getCategory().getId() != null) {
            if (!validCats.contains(product.getCategory().getId())) {
                throw new BusinessException("Invalid category selected or access denied");
            }
        }
        if (product.getUom() != null && product.getUom().getId() != null) {
            if (!validUoms.contains(product.getUom().getId())) {
                throw new BusinessException("Invalid UOM selected or access denied");
            }
        }
    }
}
