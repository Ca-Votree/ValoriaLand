package vn.valoria.land.api.model;

import java.math.BigDecimal;

/**
 * Immutable per-land price overrides, expressed in currency minor units.
 *
 * @param rentalOverride rental price override, or {@code null} to inherit
 * @param saleOverride sale price override, or {@code null} to inherit
 */
public record LandPricing(Money rentalOverride, Money saleOverride) {
    /** Converts legacy major-unit values at the API boundary. */
    public static LandPricing fromMajorUnits(double rental, double sale) {
        return new LandPricing(toMoney(rental), toMoney(sale));
    }

    /** Returns a pricing value with both prices inherited from land type/global defaults. */
    public static LandPricing none() {
        return new LandPricing(null, null);
    }

    private static Money toMoney(double amount) {
        if (!Double.isFinite(amount) || amount < 0) {
            throw new IllegalArgumentException("Price must be finite and non-negative");
        }
        return Money.of(BigDecimal.valueOf(amount), 2);
    }

    public double rentalAsMajorUnits() {
        return rentalOverride == null ? 0 : rentalOverride.toBigDecimal(2).doubleValue();
    }

    public double saleAsMajorUnits() {
        return saleOverride == null ? 0 : saleOverride.toBigDecimal(2).doubleValue();
    }
}
