package vn.valoria.land.api;

import vn.valoria.land.api.model.Rental;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface RentalAPI {
    CompletableFuture<RentalResult> rent(UUID player, String landId);
    CompletableFuture<RentalResult> renew(UUID player, String landId, int days);
    CompletableFuture<Optional<Rental>> getRental(String landId);
}
