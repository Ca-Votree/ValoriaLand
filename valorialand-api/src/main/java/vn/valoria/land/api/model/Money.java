package vn.valoria.land.api.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public record Money(long minorUnits) {
    public Money {
        if (minorUnits < 0) {
            throw new IllegalArgumentException("Money cannot be negative");
        }
    }

    public static Money zero() {
        return new Money(0L);
    }

    public static Money ofMinorUnits(long minorUnits) {
        return new Money(minorUnits);
    }

    public static Money of(BigDecimal amount, int currencyScale) {
        Objects.requireNonNull(amount, "amount");
        if (currencyScale < 0 || currencyScale > 9) {
            throw new IllegalArgumentException("Invalid currency scale");
        }
        if (amount.signum() < 0) {
            throw new IllegalArgumentException("Money cannot be negative");
        }
        BigDecimal multiplier = BigDecimal.TEN.pow(currencyScale);
        try {
            BigDecimal minor = amount.setScale(currencyScale, RoundingMode.UNNECESSARY).multiply(multiplier);
            if (minor.stripTrailingZeros().scale() > 0) {
                throw new ArithmeticException("Money has too many fractional digits");
            }
            return new Money(minor.longValueExact());
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Money is outside the supported range", exception);
        }
    }

    public BigDecimal toBigDecimal(int currencyScale) {
        if (currencyScale < 0 || currencyScale > 9) {
            throw new IllegalArgumentException("Invalid currency scale");
        }
        return BigDecimal.valueOf(minorUnits).movePointLeft(currencyScale);
    }

    public Money add(Money other) {
        Objects.requireNonNull(other, "other");
        if (minorUnits > Long.MAX_VALUE - other.minorUnits) {
            throw new ArithmeticException("Money addition overflow");
        }
        return new Money(minorUnits + other.minorUnits);
    }
}
