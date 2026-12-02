package com.restaurant.pos.qrmenu.command;

import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.domain.ProductChannel;
import com.restaurant.pos.product.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QrOrderCommandServiceChannelTest {

    @Mock
    private ProductRepository productRepository;

    @InjectMocks
    private QrOrderCommandService service;

    private final UUID clientId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();
    private Product product;

    @BeforeEach
    void setUp() {
        product = new Product();
        product.setId(UUID.randomUUID());
        product.setClientId(clientId);
        product.setOrgId(orgId);
        product.setName("Latte");
        product.setPrice(BigDecimal.TEN);
        when(productRepository.findWithCategoryById(product.getId())).thenReturn(Optional.of(product));
    }

    @Test
    void productVisibleOnQrIsOrderable() {
        assertThat(service.findOrderableProduct(product.getId(), clientId, orgId)).contains(product);
    }

    @Test
    void productHiddenOnQrScanIsRejected() {
        product.setHiddenChannelSet(Set.of(ProductChannel.QR_SCAN));
        assertThat(service.findOrderableProduct(product.getId(), clientId, orgId)).isEmpty();
    }

    @Test
    void productHiddenOnlyOnDeliveryIsStillOrderableOnQr() {
        product.setHiddenChannelSet(Set.of(ProductChannel.DELIVERY));
        assertThat(service.findOrderableProduct(product.getId(), clientId, orgId)).contains(product);
    }

    @Test
    void ingredientIsRejected() {
        product.setIngredient(true);
        assertThat(service.findOrderableProduct(product.getId(), clientId, orgId)).isEmpty();
    }

    @Test
    void otherTenantProductIsRejected() {
        assertThat(service.findOrderableProduct(product.getId(), UUID.randomUUID(), orgId)).isEmpty();
    }
}
