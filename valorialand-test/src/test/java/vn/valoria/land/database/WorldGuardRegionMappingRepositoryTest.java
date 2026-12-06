package vn.valoria.land.database;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldGuardRegionMappingRepositoryTest {
    @Test
    void persistsOwnershipStateAndPreventsRegionIdReuse() throws Exception {
        try (TestDatabase database = new TestDatabase()) {
            WorldGuardRegionMappingRepository repository = new WorldGuardRegionMappingRepository(database);

            WorldGuardRegionMapping pending = repository.reserve(
                    "plot_one", "world", "valoria_land_plot_one", "fingerprint").join();

            assertEquals(WorldGuardRegionMapping.State.PENDING, pending.state());
            assertEquals("fingerprint",
                    repository.findByLandId("PLOT_ONE").join().orElseThrow().expectedFingerprint());
            repository.markActive("plot_one", "verified-fingerprint").join();
            assertEquals(WorldGuardRegionMapping.State.ACTIVE,
                    repository.findByLandId("plot_one").join().orElseThrow().state());
            assertEquals("verified-fingerprint",
                    repository.findAll().join().get(0).expectedFingerprint());
            assertThrows(RuntimeException.class, () -> repository.reserve(
                    "plot_two", "world", "valoria_land_plot_one", "other").join());
            repository.removePending("plot_one").join();
            assertEquals(WorldGuardRegionMapping.State.ACTIVE,
                    repository.findByLandId("plot_one").join().orElseThrow().state());
            repository.delete("plot_one").join();
            assertTrue(repository.findByLandId("plot_one").join().isEmpty());
        }
    }

    @Test
    void removesUnfinishedReservationWithoutDeletingActiveMapping() throws Exception {
        try (TestDatabase database = new TestDatabase()) {
            WorldGuardRegionMappingRepository repository = new WorldGuardRegionMappingRepository(database);
            repository.reserve("plot_one", "world", "valoria_land_plot_one", "initial").join();
            repository.removePending("plot_one").join();
            assertTrue(repository.findByLandId("plot_one").join().isEmpty());
        }
    }

    private static final class TestDatabase implements AsyncDatabase, AutoCloseable {
        private final String url = "jdbc:sqlite:file:" + UUID.randomUUID() + "?mode=memory&cache=shared";
        private final Connection keeper;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();

        private TestDatabase() throws Exception {
            keeper = DriverManager.getConnection(url);
            SchemaMigrator.migrate(keeper);
        }

        @Override
        public Connection getConnection() throws java.sql.SQLException {
            return DriverManager.getConnection(url);
        }

        @Override
        public <T> CompletableFuture<T> supplyAsync(Supplier<T> task) {
            return CompletableFuture.supplyAsync(task, executor);
        }

        @Override
        public void close() throws Exception {
            executor.shutdown();
            keeper.close();
        }
    }
}
