package vn.valoria.land.database;

import vn.valoria.land.api.model.Transaction;
import vn.valoria.land.api.model.TransactionStatus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class TransactionRepository {
    public record JournalEntry(UUID id, UUID transactionId, String entryType, String details, Instant createdAt) {}

    private final AsyncDatabase database;

    public TransactionRepository(AsyncDatabase database) {
        this.database = database;
    }

    public CompletableFuture<Optional<Transaction>> findById(UUID txId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT * FROM transactions WHERE id=?")) {
                stmt.setString(1, txId.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(readTx(rs)) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Optional<Transaction>> findByIdempotencyKey(String key) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT * FROM transactions WHERE idempotency_key=?")) {
                stmt.setString(1, key);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(readTx(rs)) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<Transaction>> listRecent(int limit, TransactionStatus filterStatus) {
        int safeLimit = Math.min(Math.max(1, limit), 100);
        return database.supplyAsync(() -> {
            List<Transaction> list = new ArrayList<>();
            String sql = filterStatus == null
                    ? "SELECT * FROM transactions ORDER BY created_at DESC LIMIT ?"
                    : "SELECT * FROM transactions WHERE status=? ORDER BY created_at DESC LIMIT ?";
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(sql)) {
                if (filterStatus == null) {
                    stmt.setInt(1, safeLimit);
                } else {
                    stmt.setString(1, filterStatus.name());
                    stmt.setInt(2, safeLimit);
                }
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        list.add(readTx(rs));
                    }
                }
                return List.copyOf(list);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<Transaction>> findIncomplete() {
        return database.supplyAsync(() -> {
            List<Transaction> list = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement("""
                         SELECT * FROM transactions
                         WHERE status IN ('CREATED','PROCESSING','ECONOMY_COMPLETED','DATA_COMMITTED','REFUND_PENDING')
                         ORDER BY created_at ASC
                         """);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    list.add(readTx(rs));
                }
                return List.copyOf(list);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<JournalEntry>> getJournal(UUID txId) {
        return database.supplyAsync(() -> {
            List<JournalEntry> entries = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT * FROM transaction_journal WHERE transaction_id=? ORDER BY created_at ASC")) {
                stmt.setString(1, txId.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        entries.add(new JournalEntry(
                                UUID.fromString(rs.getString("id")),
                                UUID.fromString(rs.getString("transaction_id")),
                                rs.getString("entry_type"),
                                rs.getString("details"),
                                Instant.ofEpochMilli(rs.getLong("created_at"))));
                    }
                }
                return List.copyOf(entries);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public static void appendJournal(Connection connection, UUID txId, String entryType, String details)
            throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("""
                INSERT INTO transaction_journal(id, transaction_id, entry_type, details, created_at)
                VALUES(?,?,?,?,?)
                """)) {
            stmt.setString(1, UUID.randomUUID().toString());
            stmt.setString(2, txId.toString());
            stmt.setString(3, entryType);
            stmt.setString(4, details);
            stmt.setLong(5, Instant.now().toEpochMilli());
            stmt.executeUpdate();
        }
    }

    public static boolean hasJournalEntry(Connection connection, UUID txId, String entryType) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT 1 FROM transaction_journal WHERE transaction_id=? AND entry_type=?")) {
            stmt.setString(1, txId.toString());
            stmt.setString(2, entryType);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private Transaction readTx(ResultSet rs) throws SQLException {
        String playerRaw = rs.getString("player_uuid");
        long completedRaw = rs.getLong("completed_at");
        Instant completedAt = rs.wasNull() ? null : Instant.ofEpochMilli(completedRaw);
        String statusRaw = rs.getString("status");
        TransactionStatus status;
        try {
            status = TransactionStatus.valueOf(statusRaw);
        } catch (IllegalArgumentException ignored) {
            status = "PENDING".equals(statusRaw) ? TransactionStatus.CREATED : TransactionStatus.FAILED;
        }
        return new Transaction(
                UUID.fromString(rs.getString("id")),
                rs.getString("idempotency_key"),
                playerRaw == null || playerRaw.isBlank() ? null : UUID.fromString(playerRaw),
                rs.getString("land_id"),
                rs.getString("transaction_type"),
                rs.getDouble("amount"),
                rs.getInt("currency_scale"),
                status,
                Instant.ofEpochMilli(rs.getLong("created_at")),
                completedAt,
                rs.getString("failure_reason"),
                rs.getString("details"));
    }
}
