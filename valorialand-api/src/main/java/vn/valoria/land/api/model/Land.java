package vn.valoria.land.api.model;

import java.util.Objects;
import java.util.UUID;

/** Immutable land view with price values represented canonically as minor-unit money. */
public record Land(
        String id,
        String name,
        String type,
        LandStatus status,
        UUID worldId,
        String worldName,
        long area,
        LandPricing pricing
) {
    public Land {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(pricing, "pricing");
    }

    public Land(String id, String name, String type, LandStatus status, UUID worldId,
                String worldName, long area, double rentalPrice, double salePrice) {
        this(id, name, type, status, worldId, worldName, area,
                LandPricing.fromMajorUnits(rentalPrice, salePrice));
    }

    /** Returns the rental price in major currency units for legacy integrations. */
    public double rentalPrice() {
        return pricing.rentalAsMajorUnits();
    }

    /** Returns the sale price in major currency units for legacy integrations. */
    public double salePrice() {
        return pricing.saleAsMajorUnits();
    }
}
