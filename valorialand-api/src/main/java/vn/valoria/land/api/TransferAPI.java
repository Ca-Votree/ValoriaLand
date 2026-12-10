package vn.valoria.land.api;

import vn.valoria.land.api.model.LandTransfer;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface TransferAPI {
    CompletableFuture<TransferResult> transferRental(UUID from, UUID to, String landId);

    CompletableFuture<TransferResult> transferOwnership(UUID from, UUID to, String landId);

    default CompletableFuture<TransferResult> requestTransfer(UUID from, UUID to, String landId) {
        return CompletableFuture.completedFuture(new TransferResult(false, "transfer.unavailable"));
    }

    default CompletableFuture<TransferResult> acceptTransfer(UUID recipient, UUID transferId) {
        return CompletableFuture.completedFuture(new TransferResult(false, "transfer.unavailable"));
    }

    default CompletableFuture<TransferResult> rejectTransfer(UUID recipient, UUID transferId) {
        return CompletableFuture.completedFuture(new TransferResult(false, "transfer.unavailable"));
    }

    default CompletableFuture<TransferResult> cancelTransfer(UUID initiator, UUID transferId) {
        return CompletableFuture.completedFuture(new TransferResult(false, "transfer.unavailable"));
    }

    default CompletableFuture<List<LandTransfer>> getIncomingTransfers(UUID recipient) {
        return CompletableFuture.completedFuture(List.of());
    }
}
