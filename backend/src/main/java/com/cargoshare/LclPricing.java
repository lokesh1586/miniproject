package com.cargoshare;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;

import com.fasterxml.jackson.annotation.JsonFormat;

final class LclPricing {
    private LclPricing() {}

    record Quote(String currency, BigDecimal cargoCbm, BigDecimal metricTons, BigDecimal chargeableWm,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal freight,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal handlingFee,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal surcharge,
                 BigDecimal taxPercent,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal tax,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal total) {}

    static Quote calculate(BigDecimal cbm, BigDecimal grossWeightKg, ProviderListingController.Listing tariff) {
        BigDecimal metricTons = grossWeightKg.movePointLeft(3);
        BigDecimal wm = cbm.max(metricTons);
        int scale = Currency.getInstance(tariff.currency()).getDefaultFractionDigits();
        BigDecimal freight = round(wm.multiply(tariff.freightRatePerWm()).max(tariff.minimumFreightCharge()), scale);
        BigDecimal handling = round(tariff.handlingFee(), scale);
        BigDecimal surcharge = round(tariff.surcharge(), scale);
        BigDecimal subtotal = freight.add(handling).add(surcharge);
        BigDecimal tax = round(subtotal.multiply(tariff.taxPercent()).movePointLeft(2), scale);
        return new Quote(tariff.currency(), cbm, metricTons, wm, freight, handling, surcharge,
                tariff.taxPercent(), tax, subtotal.add(tax));
    }

    private static BigDecimal round(BigDecimal amount, int scale) {
        return amount.setScale(scale, RoundingMode.HALF_UP);
    }
}
