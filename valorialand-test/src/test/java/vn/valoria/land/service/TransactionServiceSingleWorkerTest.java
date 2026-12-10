package vn.valoria.land.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.valoria.land.api.model.Money;
import vn.valoria.land.api.model.TransactionStatus;
import vn.valoria.land.database.AsyncDatabase;
import vn.valoria.land.database.SchemaMigrator;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransactionServiceSingleWorkerTest {
    @Test
    void completesChargeWithoutBlockingItsOnlyDatabaseWorker(@TempDir Path directory) throws Exception {
        try (SingleThreadDatabase database = new SingleThreadDatabase(directory.resolve("complete.db"))) {
            TransactionService service = service(database);

            TransactionService.ExecutionResult result = assertTimeoutPreemptively(
                    java.time.Duration.ofSeconds(5),
                    () -> service.executeCharge(
                            UUID.randomUUID(), null, "SALE", "land-one", "SALE",
                            Money.zero(), "complete-key", "", false,
                            (connection, txId) -> {}, tx -> {}).get(4, TimeUnit.SECONDS));

            assertTrue(result.success());
            assertEquals(TransactionStatus.COMPLETED, result.transaction().status());
            assertEquals(List.of(
                    "CREATED", "PROCESSING", "ECONOMY_COMPLETED", "DATA_COMMITTED", "COMPLETED"),
                    service.repository().getJournal(result.transaction().id()).get(4, TimeUnit.SECONDS)
                            .stream().map(entry -> entry.entryType()).toList());
        }
    }

    @Test
    void refundsFailedDomainCommitAndKeepsStatusJournalConsistent(@TempDir Path directory) throws Exception {
        try (SingleThreadDatabase database = new SingleThreadDatabase(directory.resolve("refund.db"))) {
            TransactionService service = service(database);

            TransactionService.ExecutionResult result = assertTimeoutPreemptively(
                    java.time.Duration.ofSeconds(5),
                    () -> service.executeCharge(
                            UUID.randomUUID(), null, "SALE", "land-two", "SALE",
                            Money.ofMinorUnits(100), "refund-key", "", false,
                            (connection, txId) -> { throw new SQLException("expected commit failure"); },
                            tx -> {}).get(4, TimeUnit.SECONDS));

            assertFalse(result.success());
            var stored = service.repository().findById(result.transaction().id()).get(4, TimeUnit.SECONDS);
            assertTrue(stored.isPresent());
            assertEquals(TransactionStatus.REFUNDED, stored.get().status());
            assertEquals(List.of(
                    "CREATED", "PROCESSING", "WITHDRAW_INTENT", "ECONOMY_COMPLETED",
                    "REFUND_PENDING", "REFUNDED"),
                    service.repository().getJournal(result.transaction().id()).get(4, TimeUnit.SECONDS)
                            .stream().map(entry -> entry.entryType()).toList());
        }
    }

    private static TransactionService service(AsyncDatabase database) {
        return new TransactionService(database, new TransactionService.EconomyGateway() {
            @Override
            public CompletableFuture<Boolean> withdraw(UUID player, double amount, String key) {
                return CompletableFuture.completedFuture(true);
            }

            @Override
            public CompletableFuture<Boolean> deposit(UUID player, double amount, String key) {
                return CompletableFuture.completedFuture(true);
            }
        }, Runnable::run, Logger.getLogger(TransactionServiceSingleWorkerTest.class.getName()));
    }

    private static final class SingleThreadDatabase implements AsyncDatabase, AutoCloseable {
        private final String jdbcUrl;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();

        private SingleThreadDatabase(Path file) throws SQLException {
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
