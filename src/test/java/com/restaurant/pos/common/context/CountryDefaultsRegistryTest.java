package com.restaurant.pos.common.context;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CountryDefaultsRegistryTest {

    @Test
    void resolvesMaldivesDefaultsByIsoAndName() {
        CountryDefaultsRegistry.CountryDefaults byIso = CountryDefaultsRegistry.resolve("MV");
        assertThat(byIso.isoCode()).isEqualTo("MV");
        assertThat(byIso.defaultTimezone()).isEqualTo("Indian/Maldives");
        assertThat(byIso.currencyCode()).isEqualTo("MVR");
        assertThat(byIso.currencySymbol()).isEqualTo("Rf");
        assertThat(byIso.decimalPlaces()).isEqualTo(2);

        CountryDefaultsRegistry.CountryDefaults byName = CountryDefaultsRegistry.resolve("Maldives");
        assertThat(byName).isEqualTo(byIso);
    }

    @Test
    void resolvesThreeDecimalCurrenciesAndAliases() {
        CountryDefaultsRegistry.CountryDefaults oman = CountryDefaultsRegistry.resolve("OM");
        assertThat(oman.currencyCode()).isEqualTo("OMR");
        assertThat(oman.decimalPlaces()).isEqualTo(3);

        assertThat(CountryDefaultsRegistry.resolve("UAE").isoCode()).isEqualTo("AE");
        assertThat(CountryDefaultsRegistry.resolve("UK").isoCode()).isEqualTo("GB");
    }

    @Test
    void handlesBlankVsUnknownCountries() {
        assertThat(CountryDefaultsRegistry.resolve(null).isoCode()).isEqualTo("IN");
        assertThat(CountryDefaultsRegistry.resolve(" ").isoCode()).isEqualTo("IN");

        CountryDefaultsRegistry.CountryDefaults fallback = CountryDefaultsRegistry.resolve("OTHERS");
        assertThat(fallback.currencyCode()).isEqualTo("USD");
        assertThat(fallback.defaultTimezone()).isEqualTo("UTC");
    }

    @Test
    void resolvesTimezoneSafely() {
        assertThat(CountryDefaultsRegistry.resolveTimezone("Asia/Calcutta", "IN")).isEqualTo("Asia/Kolkata");
        assertThat(CountryDefaultsRegistry.resolveTimezone("America/Los_Angeles", "US")).isEqualTo("America/Los_Angeles");
        assertThat(CountryDefaultsRegistry.resolveTimezone("Invalid/Zone", "MV")).isEqualTo("Indian/Maldives");
    }
}
