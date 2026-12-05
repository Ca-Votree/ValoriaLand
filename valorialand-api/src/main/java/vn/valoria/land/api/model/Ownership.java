package vn.valoria.land.api.model;

import java.time.Instant;
import java.util.UUID;

public record Ownership(
        UUID id,
        String landId,
        UUID owner,
        double purchasePrice,
        Instant purchasedAt,
        OwnershipStatus status
) {}
