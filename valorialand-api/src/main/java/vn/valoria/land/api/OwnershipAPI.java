package vn.valoria.land.api;

import vn.valoria.land.api.model.Ownership;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface OwnershipAPI {
    CompletableFuture<OwnershipResult> purchase(UUID player, String landId);
    CompletableFuture<Optional<Ownership>> getOwnership(String landId);
}
