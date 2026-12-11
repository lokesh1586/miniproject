package com.cargoshare;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LclPricingTests {
    @Test
    void usesVolumeWhenItExceedsMetricTons() {
        var quote = LclPricing.calculate(decimal("1.5"), decimal("1000"),
                tariff("USD", "20", "0", "0", "0", "0"));
        assertEquals(decimal("1.5"), quote.chargeableWm());
        assertEquals(decimal("30.00"), quote.total());
    }

    @Test
    void usesWeightWhenMetricTonsExceedVolume() {
        var quote = LclPricing.calculate(decimal("1.5"), decimal("2250"),
                tariff("USD", "20", "0", "0", "0", "0"));
        assertEquals(decimal("2.250"), quote.metricTons());
        assertEquals(decimal("2.250"), quote.chargeableWm());
        assertEquals(decimal("45.00"), quote.freight());
    }

    @Test
    void appliesMinimumAndRoundsLineItemsAndTaxBeforeSumming() {
        var quote = LclPricing.calculate(decimal("1"), decimal("1000"),
                tariff("USD", "20", "40.005", "5.005", "2.004", "7.5"));
        assertEquals(decimal("40.01"), quote.freight());
        assertEquals(decimal("5.01"), quote.handlingFee());
        assertEquals(decimal("2.00"), quote.surcharge());
        assertEquals(decimal("3.53"), quote.tax());
        assertEquals(decimal("50.55"), quote.total());
    }

    @Test
    void roundsToTheListingCurrencyMinorUnit() {
        var quote = LclPricing.calculate(decimal("0.125"), decimal("1"),
                tariff("JPY", "100", "0", "0", "0", "0"));
        assertEquals(decimal("13"), quote.total());
    }

    private static ProviderListingController.Listing tariff(String currency, String rate, String minimum,
                                                             String handling, String surcharge, String tax) {
        return new ProviderListingController.Listing(null, null, null, null, null, null,
                currency, decimal(rate), null, null, false, decimal(minimum), decimal(handling),
                decimal(surcharge), decimal(tax), null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }
}
