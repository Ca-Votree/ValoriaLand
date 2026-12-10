package vn.valoria.land.api.model;

import java.time.Instant;
import java.util.UUID;

public record Transaction(
        UUID id,
        String idempotencyKey,
        UUID player,
        String landId,
        String type,
        double amount,
        int currencyScale,
        TransactionStatus status,
        Instant createdAt,
        Instant completedAt,
        String failureReason,
        String details
) {
    public Transaction(
            UUID id,
            String idempotencyKey,
            UUID player,
            String landId,
            String type,
            double amount,
            TransactionStatus status,
            Instant createdAt,
            Instant completedAt,
            String failureReason
    ) {
        this(id, idempotencyKey, player, landId, type, amount, 2, status, createdAt, completedAt, failureReason, null);
    }
}
