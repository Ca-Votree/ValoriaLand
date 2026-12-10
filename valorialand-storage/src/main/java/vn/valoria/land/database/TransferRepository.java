package vn.valoria.land.database;

import vn.valoria.land.api.model.LandTransfer;
import vn.valoria.land.api.model.TransferStatus;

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

public final class TransferRepository {
    private final AsyncDatabase database;

    public TransferRepository(AsyncDatabase database) {
        this.database = database;
    }

    public CompletableFuture<Optional<LandTransfer>> findById(UUID id) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT * FROM land_transfers WHERE id=?")) {
                stmt.setString(1, id.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(read(rs)) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<LandTransfer>> findPendingForRecipient(UUID recipient) {
        return database.supplyAsync(() -> {
            List<LandTransfer> list = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT * FROM land_transfers WHERE to_uuid=? AND status='PENDING' ORDER BY created_at DESC")) {
                stmt.setString(1, recipient.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) list.add(read(rs));
                }
                return List.copyOf(list);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<LandTransfer>> findPendingForLand(String landId) {
        return database.supplyAsync(() -> {
            List<LandTransfer> list = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT * FROM land_transfers WHERE land_id=? AND status='PENDING'")) {
                stmt.setString(1, landId);
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) list.add(read(rs));
                }
                return List.copyOf(list);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> insert(LandTransfer transfer) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement("""
                         INSERT INTO land_transfers(id, land_id, from_uuid, to_uuid, transfer_type,
                             status, fee_minor, price_minor, deposit_minor, expires_at, created_at, accepted_at)
                         VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                         """)) {
                stmt.setString(1, transfer.id().toString());
                stmt.setString(2, transfer.landId());
                stmt.setString(3, transfer.fromUuid().toString());
                stmt.setString(4, transfer.toUuid().toString());
                stmt.setString(5, transfer.transferType());
                stmt.setString(6, transfer.status().name());
                stmt.setLong(7, transfer.feeMinor());
                stmt.setLong(8, transfer.priceMinor());
                stmt.setLong(9, transfer.depositMinor());
                if (transfer.expiresAt() == null) stmt.setNull(10, java.sql.Types.BIGINT);
                else stmt.setLong(10, transfer.expiresAt().toEpochMilli());
                stmt.setLong(11, transfer.createdAt().toEpochMilli());
                if (transfer.acceptedAt() == null) stmt.setNull(12, java.sql.Types.BIGINT);
                else stmt.setLong(12, transfer.acceptedAt().toEpochMilli());
                stmt.executeUpdate();
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Boolean> updateStatus(UUID id, TransferStatus from, TransferStatus to, Instant acceptedAt) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "UPDATE land_transfers SET status=?, accepted_at=? WHERE id=? AND status=?")) {
                stmt.setString(1, to.name());
                if (acceptedAt == null) stmt.setNull(2, java.sql.Types.BIGINT);
                else stmt.setLong(2, acceptedAt.toEpochMilli());
                stmt.setString(3, id.toString());
                stmt.setString(4, from.name());
                return stmt.executeUpdate() == 1;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Integer> expireOlderThan(long nowMillis) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "UPDATE land_transfers SET status='EXPIRED' WHERE status='PENDING' AND expires_at IS NOT NULL AND expires_at <= ?")) {
                stmt.setLong(1, nowMillis);
                return stmt.executeUpdate();
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    private LandTransfer read(ResultSet rs) throws SQLException {
        long expiresRaw = rs.getLong("expires_at");
        Instant expiresAt = rs.wasNull() ? null : Instant.ofEpochMilli(expiresRaw);
        long acceptedRaw = rs.getLong("accepted_at");
        Instant acceptedAt = rs.wasNull() ? null : Instant.ofEpochMilli(acceptedRaw);
        return new LandTransfer(
                UUID.fromString(rs.getString("id")),
                rs.getString("land_id"),
                UUID.fromString(rs.getString("from_uuid")),
                UUID.fromString(rs.getString("to_uuid")),
                rs.getString("transfer_type"),
                TransferStatus.valueOf(rs.getString("status")),
                rs.getLong("fee_minor"),
                rs.getLong("price_minor"),
                rs.getLong("deposit_minor"),
                expiresAt,
                Instant.ofEpochMilli(rs.getLong("created_at")),
                acceptedAt);
    }
}
