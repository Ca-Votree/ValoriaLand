package vn.valoria.land.database;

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

public final class NameCacheRepository {
    private final AsyncDatabase database;

    public NameCacheRepository(AsyncDatabase database) {
        this.database = database;
    }

    public CompletableFuture<Void> upsert(UUID playerId, String name) {
        return database.supplyAsync(() -> {
            long now = Instant.now().toEpochMilli();
            try (Connection connection = database.getConnection()) {
                int updated;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE name_cache SET name=?, last_seen=? WHERE player_uuid=?")) {
                    update.setString(1, name);
                    update.setLong(2, now);
                    update.setString(3, playerId.toString());
                    updated = update.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO name_cache(player_uuid, name, last_seen) VALUES(?,?,?)")) {
                        insert.setString(1, playerId.toString());
                        insert.setString(2, name);
                        insert.setLong(3, now);
                        insert.executeUpdate();
                    }
                }
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Optional<UUID>> findUuidByName(String name) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT player_uuid FROM name_cache WHERE LOWER(name)=LOWER(?) ORDER BY last_seen DESC LIMIT 1")) {
                stmt.setString(1, name);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(UUID.fromString(rs.getString("player_uuid"))) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Optional<String>> findNameByUuid(UUID playerId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT name FROM name_cache WHERE player_uuid=?")) {
                stmt.setString(1, playerId.toString());
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(rs.getString("name")) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<String>> knownNames() {
        return database.supplyAsync(() -> {
            List<String> names = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT name FROM name_cache ORDER BY last_seen DESC LIMIT 200");
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) names.add(rs.getString("name"));
                return List.copyOf(names);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }
}
