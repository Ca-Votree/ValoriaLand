package vn.valoria.land.pricing;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import vn.valoria.land.api.model.LandIdValidator;
import vn.valoria.land.api.model.Money;

import java.time.Duration;
import java.util.Objects;

public final class PricingService {
    public record Price(Money rental, Money sale) {
        public Price {
            Objects.requireNonNull(rental, "rental");
            Objects.requireNonNull(sale, "sale");
        }
    }

    private final Money globalRental;
    private final Money globalSale;
    private final Cache<PriceKey, Price> cache;

    public PricingService(Money globalRental, Money globalSale) {
        this(globalRental, globalSale, 10_000, Duration.ofMinutes(5));
    }

    public PricingService(Money globalRental, Money globalSale, long maximumSize, Duration ttl) {
        this.globalRental = Objects.requireNonNull(globalRental, "globalRental");
        this.globalSale = Objects.requireNonNull(globalSale, "globalSale");
        this.cache = Caffeine.newBuilder()
                .maximumSize(maximumSize)
                .expireAfterWrite(ttl)
                .build();
    }

    private record PriceKey(String landId, Money landRentalOverride, Money landSaleOverride,
                            Money typeRental, Money typeSale) {
    }

    public Price resolve(String landId, Money landRentalOverride, Money landSaleOverride,
                         Money typeRental, Money typeSale) {
        String normalizedId = LandIdValidator.normalize(landId);
        PriceKey key = new PriceKey(normalizedId, landRentalOverride, landSaleOverride,
                typeRental, typeSale);
        return cache.get(key, ignored -> new Price(
                landRentalOverride != null ? landRentalOverride
                        : typeRental != null ? typeRental : globalRental,
                landSaleOverride != null ? landSaleOverride
                        : typeSale != null ? typeSale : globalSale));
    }

    public void invalidate(String landId) {
        String normalizedId = LandIdValidator.normalize(landId);
        cache.asMap().keySet().removeIf(key -> key.landId().equals(normalizedId));
    }

    public void invalidateAll() {
        cache.invalidateAll();
    }
}
