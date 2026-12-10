package vn.valoria.land.service;

import java.util.concurrent.CompletableFuture;

/**
 * Port for synchronizing land regions and deletions with an external protection provider (e.g. WorldGuard).
 */
public interface RegionSyncPort {
    RegionSyncPort NOOP = new RegionSyncPort() {
        @Override
        public CompletableFuture<Boolean> syncLand(String landId) {
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public CompletableFuture<Boolean> deleteLandRegion(String landId) {
            return CompletableFuture.completedFuture(true);
        }
    };

    CompletableFuture<Boolean> syncLand(String landId);

    CompletableFuture<Boolean> deleteLandRegion(String landId);
}
