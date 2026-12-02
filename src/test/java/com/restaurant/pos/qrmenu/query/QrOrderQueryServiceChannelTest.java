package com.restaurant.pos.qrmenu.query;

import com.restaurant.pos.client.domain.Client;
import com.restaurant.pos.client.repository.ClientRepository;
import com.restaurant.pos.client.repository.OrganizationRepository;
import com.restaurant.pos.common.service.SystemConfigurationService;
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
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QrOrderQueryServiceChannelTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private ClientRepository clientRepository;
    @Mock
    private OrganizationRepository organizationRepository;
    @Mock
    private SystemConfigurationService systemConfigurationService;

    @InjectMocks
    private QrOrderQueryService service;

    private final UUID clientId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();

    private Product product(String name) {
        Product p = new Product();
        p.setId(UUID.randomUUID());
        p.setClientId(clientId);
        p.setName(name);
        p.setPrice(BigDecimal.TEN);
        return p;
    }

    @BeforeEach
    void setUp() {
        Client client = new Client();
        client.setSubscriptionStatus("ACTIVE");
        client.setSubscriptionExpiryDate(LocalDateTime.now().plusDays(10));
        when(clientRepository.findById(clientId)).thenReturn(Optional.of(client));
        when(systemConfigurationService.isModuleActive(any(), any(), any())).thenReturn(true);

        Product visible = product("Visible");
        Product hiddenOnQr = product("HiddenQr");
        hiddenOnQr.setHiddenChannelSet(Set.of(ProductChannel.QR_SCAN));
        Product hiddenOnDelivery = product("HiddenDelivery");
        hiddenOnDelivery.setHiddenChannelSet(Set.of(ProductChannel.DELIVERY));
        when(productRepository.findByClientIdAndOrgIdOrGlobalAndIsActiveTrue(clientId, orgId))
                .thenReturn(List.of(visible, hiddenOnQr, hiddenOnDelivery));
    }

    @Test
    void qrMenuOmitsProductsHiddenOnQrScanOnly() {
        List<Map<String, Object>> menu = service.getMenu(clientId, orgId);
        assertThat(menu).extracting(m -> m.get("name"))
                .containsExactlyInAnyOrder("Visible", "HiddenDelivery");
    }
}
