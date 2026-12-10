package vn.valoria.land.api.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Immutable land view with price values represented canonically as minor-unit money. */
public record Land(
        String id,
        String name,
        String type,
        LandStatus status,
        LockPhase lockPhase,
        LandStatus previousStatus,
        UUID worldId,
        String worldName,
        long area,
        int minY,
        int maxY,
        LandPricing pricing,
        Optional<Location3D> spawn,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt,
        boolean enabled
) {
    public Land {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(pricing, "pricing");
        lockPhase = lockPhase == null ? LockPhase.NONE : lockPhase;
        spawn = spawn == null ? Optional.empty() : spawn;
    }

    public Land(String id, String name, String type, LandStatus status, UUID worldId,
                String worldName, long area, LandPricing pricing) {
        this(id, name, type, status,
                status == LandStatus.EXPIRED_LOCKED ? LockPhase.LOCKED : LockPhase.NONE,
                null, worldId, worldName, area, -64, 319, pricing,
                Optional.empty(), null, Instant.EPOCH, Instant.EPOCH, status != LandStatus.DISABLED);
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
