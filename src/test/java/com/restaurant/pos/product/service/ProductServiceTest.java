package com.restaurant.pos.product.service;

import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.tenant.TenantContext;
import com.restaurant.pos.inventory.repository.StockSnapshotRepository;
import com.restaurant.pos.product.domain.Category;
import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.domain.ProductRecipe;
import com.restaurant.pos.product.repository.CategoryRepository;
import com.restaurant.pos.product.repository.ProductRepository;
import com.restaurant.pos.product.repository.UomRepository;
import com.restaurant.pos.product.repository.VariantGroupRepository;
import com.restaurant.pos.product.repository.VariantOptionRepository;
import com.restaurant.pos.purchasing.repository.PricelistRepository;
import com.restaurant.pos.common.service.SystemConfigurationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductServiceTest {

    private ProductRepository productRepository;
    private CategoryRepository categoryRepository;
    private StockSnapshotRepository stockSnapshotRepository;
    private ProductService productService;
    private UUID clientId;
    private UUID branchId;
    private UUID otherBranchId;

    @BeforeEach
    void setUp() {
        productRepository = mock(ProductRepository.class);
        categoryRepository = mock(CategoryRepository.class);
        productService = new ProductService(
                productRepository,
                categoryRepository,
                mock(UomRepository.class),
                mock(VariantGroupRepository.class),
                mock(VariantOptionRepository.class),
                mock(PricelistRepository.class),
                mock(SystemConfigurationService.class),
                stockSnapshotRepository = mock(StockSnapshotRepository.class)
        );
        clientId = UUID.randomUUID();
        branchId = UUID.randomUUID();
        otherBranchId = UUID.randomUUID();
        TenantContext.setCurrentTenant(clientId);
        TenantContext.setCurrentOrg(branchId);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "owner@example.com",
                null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"))
        ));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void updateCategory_persistsSequenceNo() {
        UUID categoryId = UUID.randomUUID();
        Category existing = new Category();
        existing.setId(categoryId);
        existing.setName("Coffee");
        existing.setClientId(clientId);
        existing.setOrgId(branchId);
        when(categoryRepository.findById(categoryId)).thenReturn(Optional.of(existing));
        when(categoryRepository.save(any(Category.class))).thenAnswer(inv -> inv.getArgument(0));

        Category update = new Category();
        update.setName("Coffee");
        update.setActive(true);
        update.setSequenceNo(5);
        assertThat(productService.updateCategory(categoryId, update).getSequenceNo()).isEqualTo(5);

        update.setSequenceNo(null);
        assertThat(productService.updateCategory(categoryId, update).getSequenceNo()).isNull();
    }

    @Test
    void superAdminAllBranchesCanReadBranchOwnedProduct() {
        TenantContext.setCurrentOrg(null);
        UUID productId = UUID.randomUUID();
        Product product = branchProduct(productId, branchId);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        assertThat(productService.getProduct(productId).getId()).isEqualTo(productId);
    }

    @Test
    void superAdminSelectedBranchCannotReadAnotherBranchProduct() {
        UUID productId = UUID.randomUUID();
        Product product = branchProduct(productId, otherBranchId);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        assertThatThrownBy(() -> productService.getProduct(productId))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("another organization");
    }

    @Test
    void allBranchesUpdatePreservesBranchOwnedProductOrg() {
        TenantContext.setCurrentOrg(null);
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        Product request = Product.builder()
                .name("Updated")
                .price(new BigDecimal("20.00"))
                .category(existing.getCategory())
                .isActive(true)
                .isAvailable(true)
                .build();
        when(productRepository.findById(productId)).thenReturn(Optional.of(existing));
        when(categoryRepository.findById(existing.getCategory().getId())).thenReturn(Optional.of(existing.getCategory()));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Product saved = productService.updateProduct(productId, request);

        assertThat(saved.getOrgId()).isEqualTo(branchId);
        assertThat(saved.getName()).isEqualTo("Updated");
    }

    @Test
    void updateWithHiddenChannelsStoresThemAndKeepsDeliveryFlagInSync() {
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        existing.setDeliveryVisible(true);
        Product request = channelRequest(existing);
        request.setRequestedHiddenChannels(List.of("TABLE"));
        stubUpdate(productId, existing);

        Product saved = productService.updateProduct(productId, request);

        assertThat(saved.getHiddenChannels()).isEqualTo("TABLE");
        assertThat(saved.isDeliveryVisible()).isTrue();
    }

    @Test
    void updateHidingDeliveryViaHiddenChannelsClearsDeliveryFlag() {
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        Product request = channelRequest(existing);
        request.setRequestedHiddenChannels(List.of("DELIVERY"));
        stubUpdate(productId, existing);

        Product saved = productService.updateProduct(productId, request);

        assertThat(saved.getHiddenChannels()).isEqualTo("DELIVERY");
        assertThat(saved.isDeliveryVisible()).isFalse();
    }

    @Test
    void updateWithLegacyFlagOnlyAddsDeliveryAndKeepsOtherChannels() {
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        existing.setHiddenChannels("QR_SCAN");
        Product request = channelRequest(existing);
        request.setDeliveryVisible(false);
        stubUpdate(productId, existing);

        Product saved = productService.updateProduct(productId, request);

        assertThat(saved.getHiddenChannels()).isEqualTo("DELIVERY,QR_SCAN");
        assertThat(saved.isDeliveryVisible()).isFalse();
    }

    @Test
    void ingredientUpdateKeepsStoredChannels() {
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        existing.setIngredient(true);
        existing.setHiddenChannels("QR_SCAN");
        existing.setDeliveryVisible(true);
        Product request = channelRequest(existing);
        request.setIngredient(true);
        request.setRequestedHiddenChannels(List.of("TABLE", "DELIVERY"));
        request.setDeliveryVisible(false);
        stubUpdate(productId, existing);

        Product saved = productService.updateProduct(productId, request);

        assertThat(saved.getHiddenChannels()).isEqualTo("QR_SCAN");
        assertThat(saved.isDeliveryVisible()).isTrue();
    }

    @Test
    void createWithHiddenChannelsStoresThem() {
        com.restaurant.pos.product.domain.Category category = com.restaurant.pos.product.domain.Category.builder()
                .id(UUID.randomUUID()).name("Snacks").build();
        category.setClientId(clientId);
        when(categoryRepository.findById(category.getId())).thenReturn(Optional.of(category));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Product input = Product.builder().name("Samosa").price(new BigDecimal("15.00")).category(category).build();
        input.setRequestedHiddenChannels(List.of("DELIVERY", "TABLE"));

        Product created = productService.createProduct(input);

        assertThat(created.getHiddenChannels()).isEqualTo("DELIVERY,TABLE");
        assertThat(created.isDeliveryVisible()).isFalse();
    }

    @Test
    void channelOnlyChangeBumpsPosProductsCacheVersion() {
        com.restaurant.pos.pos.sale.query.PosCacheVersionService versionService =
                mock(com.restaurant.pos.pos.sale.query.PosCacheVersionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(productService, "posCacheInvalidationService",
                new com.restaurant.pos.pos.sale.query.PosCacheInvalidationService(versionService));
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        Product request = channelRequest(existing);
        request.setName(existing.getName());
        request.setPrice(existing.getPrice());
        request.setRequestedHiddenChannels(List.of("QR_SCAN"));
        stubUpdate(productId, existing);

        productService.updateProduct(productId, request);

        org.mockito.Mockito.verify(versionService).incrementVersion(
                com.restaurant.pos.pos.sale.query.PosCacheVersionService.Namespace.PRODUCTS, clientId, branchId);
    }

    @Test
    void upsellSummaryCarriesHiddenChannelsInEnumOrder() {
        UUID productId = UUID.randomUUID();
        Product parent = branchProduct(productId, branchId);
        Product child = branchProduct(UUID.randomUUID(), branchId);
        child.setName("Fries");
        child.setHiddenChannels("QR_SCAN,DELIVERY");
        parent.getUpsells().add(com.restaurant.pos.product.domain.ProductUpsell.builder()
                .parentProduct(parent).upsellProduct(child).isActive(true).build());
        when(productRepository.findById(productId)).thenReturn(Optional.of(parent));

        var upsells = productService.getProduct(productId).getUpsells();

        assertThat(upsells).hasSize(1);
        assertThat(upsells.get(0).getUpsellProduct().getHiddenChannels())
                .containsExactly("DELIVERY", "QR_SCAN");
    }

    @Test
    void updateResponseCarriesStoredHiddenChannels() {
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        existing.setHiddenChannels("QR_SCAN");
        Product request = channelRequest(existing);
        request.setDeliveryVisible(false);
        stubUpdate(productId, existing);

        Product saved = productService.updateProduct(productId, request);

        assertThat(saved.getRequestedHiddenChannels()).containsExactly("DELIVERY", "QR_SCAN");
    }

    @Test
    void createResponseCarriesStoredHiddenChannelsNotRawRequest() {
        com.restaurant.pos.product.domain.Category category = com.restaurant.pos.product.domain.Category.builder()
                .id(UUID.randomUUID()).name("Snacks").build();
        category.setClientId(clientId);
        when(categoryRepository.findById(category.getId())).thenReturn(Optional.of(category));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Product input = Product.builder().name("Samosa").price(new BigDecimal("15.00")).category(category).build();
        input.setRequestedHiddenChannels(List.of("table", "DELIVERY", "bogus"));

        Product created = productService.createProduct(input);

        assertThat(created.getRequestedHiddenChannels()).containsExactly("DELIVERY", "TABLE");
    }

    @Test
    void updateResponseSerializesStoredHiddenChannels() throws Exception {
        UUID productId = UUID.randomUUID();
        Product existing = branchProduct(productId, branchId);
        Product request = channelRequest(existing);
        request.setRequestedHiddenChannels(List.of("TAKEAWAY", "QR_SCAN"));
        stubUpdate(productId, existing);

        Product saved = productService.updateProduct(productId, request);
        saved.setCategory(null); // keep the JSON to the product's own fields
        com.fasterxml.jackson.databind.JsonNode json = new com.fasterxml.jackson.databind.ObjectMapper()
                .registerModule(new com.restaurant.pos.common.config.JacksonConfig().hibernate6Module()).valueToTree(saved);

        assertThat(json.get("hiddenChannels").toString()).isEqualTo("[\"QR_SCAN\"]");
    }

    private Product channelRequest(Product existing) {
        return Product.builder()
                .name("Updated")
                .price(new BigDecimal("20.00"))
                .category(existing.getCategory())
                .isActive(true)
                .isAvailable(true)
                .build();
    }

    private void stubUpdate(UUID productId, Product existing) {
        when(productRepository.findById(productId)).thenReturn(Optional.of(existing));
        when(categoryRepository.findById(existing.getCategory().getId())).thenReturn(Optional.of(existing.getCategory()));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void createProductDefaultsToBranchWiseWhenIsClientWiseNotSpecified() {
        TenantContext.setCurrentOrg(branchId);
        com.restaurant.pos.product.domain.Category category = com.restaurant.pos.product.domain.Category.builder()
                .id(UUID.randomUUID())
                .name("Snacks")
                .build();
        category.setClientId(clientId);
        when(categoryRepository.findById(category.getId())).thenReturn(Optional.of(category));
        when(productRepository.existsByNameAndClientIdAndOrgIdOrGlobalAndIdNot(any(), any(), any(), any())).thenReturn(false);
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Product input = Product.builder()
                .name("Samosa")
                .price(new BigDecimal("15.00"))
                .category(category)
                .build();

        Product created = productService.createProduct(input);

        assertThat(created.getOrgId()).isEqualTo(branchId);
        assertThat(created.getIsClientWise()).isFalse();
    }

    @Test
    void createProductSetsOrgIdToNullWhenIsClientWiseIsTrue() {
        TenantContext.setCurrentOrg(branchId);
        com.restaurant.pos.product.domain.Category category = com.restaurant.pos.product.domain.Category.builder()
                .id(UUID.randomUUID())
                .name("Snacks")
                .build();
        category.setClientId(clientId);
        when(categoryRepository.findById(category.getId())).thenReturn(Optional.of(category));
        when(productRepository.existsByNameAndClientIdAndOrgIdOrGlobalAndIdNot(any(), any(), any(), any())).thenReturn(false);
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Product input = Product.builder()
                .name("Chai")
                .price(new BigDecimal("10.00"))
                .category(category)
                .isClientWise(true)
                .build();

        Product created = productService.createProduct(input);

        assertThat(created.getOrgId()).isNull();
        assertThat(created.getIsClientWise()).isTrue();
    }

    @Test
    void bulkCreateReusesExistingActiveProductWithSameName() {
        Product existing = branchProduct(UUID.randomUUID(), branchId);
        existing.setName("Britannia Marie Gold 300g");
        when(productRepository.findByClientIdAndOrgIdOrGlobal(clientId, branchId)).thenReturn(List.of(existing));
        when(productRepository.saveAll(any())).thenAnswer(invocation -> invocation.getArgument(0));

        // Same name with different case and spacing, as the AI bill scanner may submit it
        Product scanned = Product.builder().name("  britannia  marie gold 300G ").price(BigDecimal.ZERO).build();
        Product brandNew = Product.builder().name("Amul Butter 500g").price(BigDecimal.ZERO).build();

        List<Product> result = productService.bulkCreateProducts(new java.util.ArrayList<>(List.of(scanned, brandNew)));

        assertThat(result).hasSize(2);
        assertThat(result.get(0)).isSameAs(existing);
        assertThat(result.get(1).getName()).isEqualTo("Amul Butter 500g");
        org.mockito.ArgumentCaptor<List<Product>> saved = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(productRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(Product::getName).containsExactly("Amul Butter 500g");
    }

    @Test
    void bulkCreateCreatesRepeatedBatchNameOnlyOnce() {
        when(productRepository.saveAll(any())).thenAnswer(invocation -> invocation.getArgument(0));

        Product first = Product.builder().name("Toned Milk 1L").price(BigDecimal.ZERO).build();
        Product repeat = Product.builder().name("toned milk 1l").price(BigDecimal.ZERO).build();

        List<Product> result = productService.bulkCreateProducts(new java.util.ArrayList<>(List.of(first, repeat)));

        assertThat(result).hasSize(2);
        assertThat(result.get(1)).isSameAs(result.get(0));
        org.mockito.ArgumentCaptor<List<Product>> saved = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(productRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).hasSize(1);
    }

    @Test
    void bulkCreateIgnoresInactiveProductWithSameName() {
        Product inactive = branchProduct(UUID.randomUUID(), branchId);
        inactive.setName("Old Syrup");
        inactive.setActive(false);
        when(productRepository.findByClientIdAndOrgIdOrGlobal(clientId, branchId)).thenReturn(List.of(inactive));
        when(productRepository.saveAll(any())).thenAnswer(invocation -> invocation.getArgument(0));

        Product scanned = Product.builder().name("Old Syrup").price(BigDecimal.ZERO).build();

        List<Product> result = productService.bulkCreateProducts(new java.util.ArrayList<>(List.of(scanned)));

        assertThat(result).hasSize(1);
        assertThat(result.get(0)).isNotSameAs(inactive);
        assertThat(result.get(0).getOrgId()).isEqualTo(branchId);
    }

    @Test
    void legacyIngredientProductTypeIsReplacedWithFoodType() {
        Product scanned = Product.builder().name("Mayonnaise 1 kg").price(BigDecimal.ZERO).productType("INGREDIENT").build();
        Product product = Product.builder().name("Chai").price(BigDecimal.ZERO).productType("NON_VEG").build();
        Product blank = Product.builder().name("Tea").price(BigDecimal.ZERO).build();

        assertThat(ProductService.normalizeProductType(scanned)).isEqualTo("VEG");
        assertThat(ProductService.normalizeProductType(Product.builder().name("x").price(BigDecimal.ZERO).productType("product").build()))
                .isEqualTo("VEG");
        assertThat(ProductService.normalizeProductType(product)).isEqualTo("NON_VEG");
        assertThat(ProductService.normalizeProductType(blank)).isNull();
    }

    @Test
    void addingIngredientsIsBlockedWhenProductHasStockOnHand() {
        Fixture f = recipeFixture();
        when(stockSnapshotRepository.existsByProductIdAndCurrentQuantityGreaterThan(f.existing.getId(), BigDecimal.ZERO))
                .thenReturn(true);

        assertThatThrownBy(() -> productService.updateProduct(f.existing.getId(), f.requestWithRecipe()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("has stock on hand");
        assertThat(f.existing.getRecipeLines()).isEmpty();
    }

    @Test
    void addingIngredientsIsAllowedWhenProductHasNoStock() {
        Fixture f = recipeFixture();
        when(stockSnapshotRepository.existsByProductIdAndCurrentQuantityGreaterThan(f.existing.getId(), BigDecimal.ZERO))
                .thenReturn(false);

        Product saved = productService.updateProduct(f.existing.getId(), f.requestWithRecipe());

        assertThat(saved.getRecipeLines()).hasSize(1);
    }

    @Test
    void editingAlreadyActiveIngredientDoesNotCheckStock() {
        Fixture f = recipeFixture();
        f.existing.getRecipeLines().add(ProductRecipe.builder()
                .ingredient(f.ingredient).quantity(BigDecimal.ONE).product(f.existing).build());
        when(stockSnapshotRepository.existsByProductIdAndCurrentQuantityGreaterThan(any(), any())).thenReturn(true);

        Product saved = productService.updateProduct(f.existing.getId(), f.requestWithRecipe());

        assertThat(saved.getRecipeLines()).hasSize(1);
        assertThat(saved.getRecipeLines().get(0).getQuantity()).isEqualByComparingTo("2");
    }

    private record Fixture(Product existing, Product ingredient) {
        Product requestWithRecipe() {
            Product request = Product.builder()
                    .name(existing.getName())
                    .price(existing.getPrice())
                    .category(existing.getCategory())
                    .isActive(true)
                    .isAvailable(true)
                    .build();
            request.setRecipeLines(new java.util.ArrayList<>(List.of(ProductRecipe.builder()
                    .ingredient(Product.builder().id(ingredient.getId()).build())
                    .quantity(new BigDecimal("2"))
                    .build())));
            return request;
        }
    }

    private Fixture recipeFixture() {
        Product existing = branchProduct(UUID.randomUUID(), branchId);
        existing.setRecipeLines(new java.util.ArrayList<>());
        Product ingredient = branchProduct(UUID.randomUUID(), branchId);
        ingredient.setName("Milk");
        ingredient.setIngredient(true);
        when(productRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(productRepository.findById(ingredient.getId())).thenReturn(Optional.of(ingredient));
        when(categoryRepository.findById(existing.getCategory().getId())).thenReturn(Optional.of(existing.getCategory()));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return new Fixture(existing, ingredient);
    }

    private Product branchProduct(UUID productId, UUID ownerBranchId) {
        com.restaurant.pos.product.domain.Category category = com.restaurant.pos.product.domain.Category.builder()
                .id(UUID.randomUUID())
                .name("Food")
                .build();
        category.setClientId(clientId);
        Product product = Product.builder()
                .id(productId)
                .name("Biryani")
                .price(new BigDecimal("10.00"))
                .category(category)
                .isActive(true)
                .isAvailable(true)
                .build();
        product.setClientId(clientId);
        product.setOrgId(ownerBranchId);
        return product;
    }
}
