package vn.valoria.land.api.model;

import java.time.Instant;
import java.util.UUID;

public record Rental(
        UUID id,
        String landId,
        UUID tenant,
        Instant startsAt,
        Instant expiresAt,
        double price,
        double deposit,
        RentalStatus status
) {}
