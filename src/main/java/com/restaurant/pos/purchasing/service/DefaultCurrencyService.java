package com.restaurant.pos.purchasing.service;

import com.restaurant.pos.common.context.CountryDefaultsRegistry;
import com.restaurant.pos.purchasing.domain.Currency;
import com.restaurant.pos.purchasing.repository.CurrencyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Gives every new branch (organization) a default currency matching its country
 * (defaulting to INR, symbol "Rs", 2 decimal places) when it has none.
 * Branches that already have a currency are left unchanged.
 */
@Service
@RequiredArgsConstructor
public class DefaultCurrencyService {

    static final String DEFAULT_CODE = "INR";
    static final String DEFAULT_SYMBOL = "Rs";
    static final String DEFAULT_NAME = "Indian Rupee";
    static final int DEFAULT_DECIMAL_PLACES = 2;

    private final CurrencyRepository currencyRepository;

    @Transactional
    public void ensureDefaultCurrency(UUID clientId, UUID orgId) {
        ensureDefaultCurrency(clientId, orgId, "IN");
    }

    @Transactional
    public void ensureDefaultCurrency(UUID clientId, UUID orgId, String country) {
        if (clientId == null || orgId == null || currencyRepository.existsByClientIdAndOrgId(clientId, orgId)) {
            return;
        }
        CountryDefaultsRegistry.CountryDefaults defaults = CountryDefaultsRegistry.resolve(country);
        Currency currency = Currency.builder()
                .code(defaults.currencyCode())
                .symbol(defaults.currencySymbol())
                .name(defaults.currencyName())
                .decimalPlaces(defaults.decimalPlaces())
                .countryCode(defaults.isoCode())
                .isDefault(true)
                .isactive("Y")
                .build();
        currency.setClientId(clientId);
        currency.setOrgId(orgId);
        currencyRepository.save(currency);
    }
}
