package vn.valoria.land.api;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface TransferAPI {
    CompletableFuture<TransferResult> transferRental(UUID from, UUID to, String landId);
    CompletableFuture<TransferResult> transferOwnership(UUID from, UUID to, String landId);
}
