package vn.valoria.land.api.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record LandTransfer(
        UUID id,
        String landId,
        UUID fromUuid,
        UUID toUuid,
        String transferType,
        TransferStatus status,
        long feeMinor,
        long priceMinor,
        long depositMinor,
        Instant expiresAt,
        Instant createdAt,
        Instant acceptedAt
) {
    public LandTransfer {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(landId, "landId");
        Objects.requireNonNull(fromUuid, "fromUuid");
        Objects.requireNonNull(toUuid, "toUuid");
        Objects.requireNonNull(transferType, "transferType");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
