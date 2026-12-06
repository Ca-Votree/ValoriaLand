package vn.valoria.land.pricing;

import org.junit.jupiter.api.Test;
import vn.valoria.land.api.model.Money;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PricingTest {
    @Test
    void moneyRejectsNegativeAndOverflowValues() {
        assertThrows(IllegalArgumentException.class, () -> new Money(-1));
        assertThrows(IllegalArgumentException.class, () -> Money.of(new BigDecimal("-0.01"), 2));
        assertThrows(IllegalArgumentException.class, () -> Money.of(new BigDecimal("1.001"), 2));
        assertThrows(ArithmeticException.class,
                () -> Money.ofMinorUnits(Long.MAX_VALUE).add(Money.ofMinorUnits(1)));
    }

    @Test
    void landIdNormalizationRejectsInvalidAndCanonicalizesCase() {
        assertEquals("plot_alpha", vn.valoria.land.api.model.LandIdValidator.normalize(" Plot_Alpha "));
        assertEquals("uppercase2", vn.valoria.land.api.model.LandIdValidator.normalize("UPPERCASE2"));
        assertThrows(IllegalArgumentException.class,
                () -> vn.valoria.land.api.model.LandIdValidator.normalize("ab"));
        assertThrows(IllegalArgumentException.class,
                () -> vn.valoria.land.api.model.LandIdValidator.normalize("bad land"));
    }

    @Test
    void pricingUsesLandTypeThenGlobalFallback() {
        PricingService service = new PricingService(Money.ofMinorUnits(100), Money.ofMinorUnits(500));

        assertEquals(200L, service.resolve("plot1", null, null,
                Money.ofMinorUnits(200), null).rental().minorUnits());
        assertEquals(500L, service.resolve("plot1", null, null,
                null, null).sale().minorUnits());
        assertEquals(300L, service.resolve("plot1", Money.ofMinorUnits(300), null,
                Money.ofMinorUnits(200), null).rental().minorUnits());
        assertEquals(700L, service.resolve("plot1", null, Money.ofMinorUnits(700),
                Money.ofMinorUnits(200), Money.ofMinorUnits(600)).sale().minorUnits());
        assertEquals(600L, service.resolve("plot2", null, null,
                Money.ofMinorUnits(200), Money.ofMinorUnits(600)).sale().minorUnits());
    }

    @Test
    void priceCacheDoesNotAliasDifferentPricesWithCollidingHashes() {
        PricingService service = new PricingService(Money.zero(), Money.zero());

        PricingService.Price first = service.resolve("plot1",
                Money.ofMinorUnits(100), Money.ofMinorUnits(200), null, null);
        PricingService.Price colliding = service.resolve("plot1",
                Money.ofMinorUnits(101), Money.ofMinorUnits(169), null, null);

        assertEquals(100L, first.rental().minorUnits());
        assertEquals(200L, first.sale().minorUnits());
        assertEquals(101L, colliding.rental().minorUnits());
        assertEquals(169L, colliding.sale().minorUnits());
    }
}
