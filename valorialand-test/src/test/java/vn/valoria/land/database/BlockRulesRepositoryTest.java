package vn.valoria.land.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockRulesRepositoryTest {
    @Test
    void serializesConcurrentRuleUpdatesWithoutLosingPatterns(@TempDir Path directory) throws Exception {
        try (TestDatabase database = new TestDatabase(directory.resolve("rules.db"))) {
            BlockRulesRepository repository = new BlockRulesRepository(database);
            CompletableFuture<Void> first = repository.updateLandRules("plot_one",
                    current -> current.orElse("") + "first\n");
            CompletableFuture<Void> second = repository.updateLandRules("plot_one",
                    current -> current.orElse("") + "second\n");
            CompletableFuture.allOf(first, second).get(5, TimeUnit.SECONDS);

            String saved = repository.loadLandRules("plot_one").get(5, TimeUnit.SECONDS).orElseThrow();
            assertTrue(saved.contains("first"));
            assertTrue(saved.contains("second"));
        }
    }

    private static final class TestDatabase implements AsyncDatabase, AutoCloseable {
        private final String jdbcUrl;
        private final ExecutorService executor = Executors.newFixedThreadPool(2);

        private TestDatabase(Path file) throws SQLException {
            jdbcUrl = "jdbc:sqlite:" + file.toAbsolutePath();
            try (Connection connection = getConnection()) {
                SchemaMigrator.migrate(connection);
            }
        }

        @Override
        public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(jdbcUrl);
        }

        @Override
        public <T> CompletableFuture<T> supplyAsync(Supplier<T> task) {
            return CompletableFuture.supplyAsync(task, executor);
        }

        @Override
        public void close() throws Exception {
            executor.shutdown();
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Database executor did not stop");
                }
            }
        }
    }
}
