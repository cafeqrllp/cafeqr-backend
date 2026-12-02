package com.restaurant.pos.integration.service;

import com.restaurant.pos.client.domain.Organization;
import com.restaurant.pos.client.repository.OrganizationRepository;
import com.restaurant.pos.common.exception.BusinessException;
import com.restaurant.pos.common.service.SystemConfigurationService;
import com.restaurant.pos.integration.dto.PartnerOrderRequestDto;
import com.restaurant.pos.integration.dto.StoreMenuExportDto;
import com.restaurant.pos.order.domain.Order;
import com.restaurant.pos.order.repository.OrderRepository;
import com.restaurant.pos.product.domain.Product;
import com.restaurant.pos.product.domain.ProductChannel;
import com.restaurant.pos.product.repository.ProductRepository;
import com.restaurant.pos.sequence.service.DocumentSequenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PartnerIntegrationServiceChannelTest {

    @Mock
    private OrganizationRepository organizationRepository;
    @Mock
    private OrderRepository orderRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private DocumentSequenceService sequenceService;
    @Mock
    private SystemConfigurationService systemConfigurationService;

    @InjectMocks
    private PartnerIntegrationService service;

    private final UUID clientId = UUID.randomUUID();
    private final UUID storeId = UUID.randomUUID();
    private Product product;

    @BeforeEach
    void setUp() {
        Organization store = new Organization();
        store.setId(storeId);
        store.setClientId(clientId);
        when(organizationRepository.findById(storeId)).thenReturn(Optional.of(store));
        when(orderRepository.findByOrgIdAndReference(any(), any())).thenReturn(Optional.empty());
        when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
        when(sequenceService.generateNextSequence(any(), any())).thenReturn("SO-1");

        product = new Product();
        product.setId(UUID.randomUUID());
        product.setClientId(clientId);
        product.setOrgId(storeId);
        product.setName("Latte");
        product.setPrice(BigDecimal.TEN);
        when(productRepository.findById(product.getId())).thenReturn(Optional.of(product));
        when(productRepository.findByClientIdAndOrgIdOrGlobal(clientId, storeId)).thenReturn(List.of(product));
    }

    private PartnerOrderRequestDto orderFor(Product p) {
        PartnerOrderRequestDto.ItemDto item = PartnerOrderRequestDto.ItemDto.builder()
                .externalItemId(p.getId().toString()).itemName("Latte").quantity(1)
                .unitPrice(BigDecimal.TEN).totalPrice(BigDecimal.TEN).build();
        return PartnerOrderRequestDto.builder().storeId(storeId).partnerOrderId("P-1").items(List.of(item)).build();
    }

    @Test
    void orderWithProductHiddenOnDeliveryIsRejectedAndNotSaved() {
        product.setHiddenChannelSet(Set.of(ProductChannel.DELIVERY));
        assertThatThrownBy(() -> service.ingestPartnerOrder(orderFor(product)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Invalid or unavailable item: " + product.getId());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void orderWithProductHiddenOnlyOnQrIsAccepted() {
        product.setHiddenChannelSet(Set.of(ProductChannel.QR_SCAN));
        assertThat(service.ingestPartnerOrder(orderFor(product))).isNotNull();
    }

    @Test
    void menuExportMarksProductHiddenOnDeliveryUnavailable() {
        product.setHiddenChannelSet(Set.of(ProductChannel.DELIVERY));
        StoreMenuExportDto dto = service.exportStoreMenu(storeId);
        StoreMenuExportDto.ItemDto item = dto.getCategories().get(0).getItems().get(0);
        assertThat(item.isAvailable()).isFalse();
    }

    @Test
    void menuExportKeepsProductAvailableWhenHiddenOnlyOnQr() {
        product.setHiddenChannelSet(Set.of(ProductChannel.QR_SCAN));
        StoreMenuExportDto dto = service.exportStoreMenu(storeId);
        assertThat(dto.getCategories().get(0).getItems().get(0).isAvailable()).isTrue();
    }
}
