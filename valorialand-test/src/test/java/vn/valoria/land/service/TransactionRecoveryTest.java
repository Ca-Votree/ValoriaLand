package vn.valoria.land.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.valoria.land.api.model.Transaction;
import vn.valoria.land.database.AsyncDatabase;
import vn.valoria.land.database.SchemaMigrator;
import vn.valoria.land.database.TransactionRepository;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransactionRecoveryTest {
    @Test
    void recoversEachPersistedTransactionBoundaryWithoutRepeatingWithdrawals(@TempDir Path directory)
            throws Exception {
        try (TestDatabase database = new TestDatabase(directory.resolve("recovery.db"))) {
            UUID player = UUID.randomUUID();
            Transaction created = seed(database, player, "land-created", "PROCESSING", "RENT", false, false);
            Transaction uncertain = seed(database, player, "land-uncertain", "PROCESSING", "RENT", true, true);
            Transaction paid = seed(database, player, "land-paid", "ECONOMY_COMPLETED", "RENT", true, true);
            Transaction dataCommitted = seed(database, player, "land-committed", "DATA_COMMITTED", "PURCHASE", false, true);
            Transaction refundPending = seed(database, player, "land-refund", "REFUND_PENDING", "RENT", false, true);

            AtomicInteger withdrawals = new AtomicInteger();
            AtomicInteger deposits = new AtomicInteger();
            AtomicInteger notifications = new AtomicInteger();
            AtomicInteger postCommitHooks = new AtomicInteger();
            TransactionService service = new TransactionService(database, new TransactionService.EconomyGateway() {
                @Override public CompletableFuture<Boolean> withdraw(UUID uuid, double amount, String key) {
                    withdrawals.incrementAndGet();
                    return CompletableFuture.completedFuture(true);
                }
                @Override public CompletableFuture<Boolean> deposit(UUID uuid, double amount, String key) {
                    deposits.incrementAndGet();
                    return CompletableFuture.completedFuture(true);
                }
            }, Runnable::run, Logger.getLogger(TransactionRecoveryTest.class.getName()));
            service.setManualReviewListener(ignored -> notifications.incrementAndGet());

            TransactionService.RecoveryReport report = service.recoverIncomplete(tx -> {
                if (!tx.id().equals(paid.id())) return Optional.empty();
                return Optional.of((connection, txId) -> {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO land_history(land_id,action,details,created_at) VALUES(?,?,?,?)")) {
                        insert.setString(1, tx.landId());
                        insert.setString(2, "RECOVERED_RENT");
                        insert.setString(3, "step4 committed");
                        insert.setLong(4, Instant.now().toEpochMilli());
                        insert.executeUpdate();
                    }
                });
            }, ignored -> postCommitHooks.incrementAndGet()).get(10, TimeUnit.SECONDS);

            assertEquals(1, report.failedReleased());
            assertEquals(1, report.manualReview());
            assertEquals(1, report.rolledForward());
            assertEquals(1, report.completedStep5());
            assertEquals(1, report.refunded());
            assertEquals(0, withdrawals.get(), "Recovery must never call withdraw again");
            assertEquals(1, deposits.get());
            assertEquals(1, notifications.get());
            assertEquals(2, postCommitHooks.get());

            assertEquals("FAILED", status(database, created.id()));
            assertEquals("MANUAL_REVIEW", status(database, uncertain.id()));
            assertEquals("COMPLETED", status(database, paid.id()));
            assertEquals("COMPLETED", status(database, dataCommitted.id()));
            assertEquals("REFUNDED", status(database, refundPending.id()));
            assertEquals("ACTIVE", contractState(database, paid.id()));
            assertEquals(1, recoveredDomainRows(database, paid.landId()));
        }
    }

    private static Transaction seed(TestDatabase database, UUID player, String landId, String status,
                                    String type, boolean reserve, boolean withdrawIntent) throws SQLException {
        UUID txId = UUID.randomUUID();
        UUID contractId = UUID.randomUUID();
        long createdAt = Instant.now().toEpochMilli();
        try (Connection connection = database.getConnection()) {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO transactions(id,idempotency_key,player_uuid,land_id,transaction_type,amount,
                        currency_scale,status,created_at,updated_at,details)
                    VALUES(?,?,?,?,?,25.0,2,?,?,?,?)
                    """)) {
                insert.setString(1, txId.toString());
                insert.setString(2, "recovery:" + txId);
                insert.setString(3, player.toString());
                insert.setString(4, landId);
                insert.setString(5, type);
                insert.setString(6, status);
                insert.setLong(7, createdAt);
                insert.setLong(8, createdAt);
                insert.setString(9, "test recovery");
                insert.executeUpdate();
            }
            if (reserve) {
                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO land_active_contracts(land_id,contract_type,contract_id,state,tx_id)
                        VALUES(?,'RENTAL',?,'RESERVED',?)
                        """)) {
                    insert.setString(1, landId);
                    insert.setString(2, contractId.toString());
                    insert.setString(3, txId.toString());
                    insert.executeUpdate();
                }
            }
            TransactionRepository.appendJournal(connection, txId, status, "seeded");
            if (withdrawIntent) TransactionRepository.appendJournal(connection, txId, "WITHDRAW_INTENT", "seeded");
        }
        return new Transaction(txId, "recovery:" + txId, player, landId, type, 25.0, 2,
                vn.valoria.land.api.model.TransactionStatus.valueOf(status), Instant.ofEpochMilli(createdAt),
                null, null, "test recovery");
    }

    private static String status(TestDatabase database, UUID txId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT status FROM transactions WHERE id=?")) {
            statement.setString(1, txId.toString());
            try (var result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }
    }

    private static String contractState(TestDatabase database, UUID txId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT state FROM land_active_contracts WHERE tx_id=?")) {
            statement.setString(1, txId.toString());
            try (var result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }
    }

    private static int recoveredDomainRows(TestDatabase database, String landId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM land_history WHERE land_id=? AND action='RECOVERED_RENT'")) {
            statement.setString(1, landId);
            try (var result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getInt(1);
            }
        }
    }

    private static final class TestDatabase implements AsyncDatabase, AutoCloseable {
        private final String jdbcUrl;
        private final ExecutorService executor = Executors.newFixedThreadPool(4);

        private TestDatabase(Path file) throws SQLException {
            jdbcUrl = "jdbc:sqlite:" + file.toAbsolutePath();
            try (Connection connection = getConnection()) {
                SchemaMigrator.migrate(connection);
            }
        }

        @Override public Connection getConnection() throws SQLException { return DriverManager.getConnection(jdbcUrl); }
        @Override public <T> CompletableFuture<T> supplyAsync(Supplier<T> task) {
            return CompletableFuture.supplyAsync(task, executor);
        }
        @Override public void close() throws Exception {
            executor.shutdown();
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Recovery test database executor did not stop");
                }
            }
        }
    }
}
