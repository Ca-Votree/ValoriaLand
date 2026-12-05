package vn.valoria.land.api;

import vn.valoria.land.api.model.Land;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface LandAPI {
    CompletableFuture<Optional<Land>> getLand(String landId);
    CompletableFuture<List<Land>> getPlayerLands(UUID player);
    CompletableFuture<List<Land>> getLands(int page, int pageSize);
}
