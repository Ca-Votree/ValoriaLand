package vn.valoria.land.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.LandPricing;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.api.model.LandType;
import vn.valoria.land.api.model.Money;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LandRepositoryTest {
    @Test
    void landCrudCanonicalizesIdsPersistsMinorPricesAndInvalidatesCache(@TempDir Path directory)
            throws Exception {
        try (TestDatabase database = new TestDatabase(directory.resolve("lands.db"))) {
            LandRepository repository = new LandRepository(database, 32, Duration.ofMinutes(1));
            Land land = new Land(" Plot_One ", "North Plot", "RESIDENTIAL", LandStatus.AVAILABLE,
                    UUID.randomUUID(), "world", 16,
                    new LandPricing(Money.ofMinorUnits(1250), Money.ofMinorUnits(98765)));

            Land saved = repository.save(land).join();
            assertEquals("plot_one", saved.id());
            assertEquals(12.5, saved.rentalPrice());
            assertEquals(98765L, saved.pricing().saleOverride().minorUnits());

            repository.invalidate("PLOT_ONE");
            Land loaded = repository.findById("PLOT_ONE").join().orElseThrow();
            assertEquals("North Plot", loaded.name());
            assertEquals(1250L, loaded.pricing().rentalOverride().minorUnits());
            assertEquals(98765L, loaded.pricing().saleOverride().minorUnits());

            Land updated = new Land("plot_one", "Updated", "residential", LandStatus.DISABLED,
                    land.worldId(), land.worldName(), 16, LandPricing.none());
            repository.save(updated).join();
            Land reloaded = repository.findById("plot_one").join().orElseThrow();
            assertEquals("Updated", reloaded.name());
            assertEquals(null, reloaded.pricing().rentalOverride());

            assertTrue(repository.delete("PLOT_ONE").join());
            assertFalse(repository.findById("plot_one").join().isPresent());
        }
    }

    @Test
    void landTypeCrudUsesImmutableMinorUnitDefaults(@TempDir Path directory) throws Exception {
        try (TestDatabase database = new TestDatabase(directory.resolve("types.db"))) {
            LandTypeRepository repository = new LandTypeRepository(database, 16, Duration.ofMinutes(1));
            LandType input = new LandType("farming", "Farming", Money.ofMinorUnits(250),
                    Money.ofMinorUnits(120000));

            LandType saved = repository.save(input).join();
            assertEquals("farming", saved.id());
            assertEquals(250L, repository.findById("FARMING").join().orElseThrow()
                    .rentalPrice().minorUnits());
            assertEquals(1, repository.findAll().join().size());

            repository.save(new LandType("farming", "Farm", Money.ofMinorUnits(300),
                    Money.ofMinorUnits(140000))).join();
            assertEquals("Farm", repository.findById("farming").join().orElseThrow().displayName());
            assertTrue(repository.delete("FARMING").join());
            assertFalse(repository.findById("farming").join().isPresent());
        }
    }

    private static final class TestDatabase implements AsyncDatabase, AutoCloseable {
        private final String url;
        private final ExecutorService executor = Executors.newFixedThreadPool(2);

        private TestDatabase(Path file) throws Exception {
            url = "jdbc:sqlite:" + file.toAbsolutePath();
            try (Connection connection = getConnection()) {
                SchemaMigrator.migrate(connection);
                SchemaMigrator.ensureCaseInsensitiveLandIdIndex(connection);
            }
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
        public void close() {
            executor.shutdownNow();
        }
    }
}
