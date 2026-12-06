package vn.valoria.land.database;

import vn.valoria.land.api.model.LandIdValidator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Async persistence for the region ownership map. */
public final class WorldGuardRegionMappingRepository {
    private final AsyncDatabase database;

    public WorldGuardRegionMappingRepository(AsyncDatabase database) {
        this.database = database;
    }

    public CompletableFuture<Optional<WorldGuardRegionMapping>> findByLandId(String landId) {
        String id = LandIdValidator.normalize(landId);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT land_id,world_name,region_id,state,expected_fingerprint
                         FROM land_region_mappings WHERE land_id=?
                         """)) {
                statement.setString(1, id);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? Optional.of(read(result)) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<WorldGuardRegionMapping>> findAll() {
        return database.supplyAsync(() -> {
            List<WorldGuardRegionMapping> mappings = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT land_id,world_name,region_id,state,expected_fingerprint
                         FROM land_region_mappings ORDER BY land_id
                         """);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) mappings.add(read(result));
                return List.copyOf(mappings);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Optional<WorldGuardRegionMapping>> findByRegionId(String regionId) {
        if (regionId == null || !regionId.matches("[a-z0-9_]{3,63}")) {
            throw new IllegalArgumentException("Invalid WorldGuard region ID");
        }
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT land_id,world_name,region_id,state,expected_fingerprint
                         FROM land_region_mappings WHERE region_id=?
                         """)) {
                statement.setString(1, regionId);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? Optional.of(read(result)) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<WorldGuardRegionMapping> reserve(
            String landId, String worldName, String regionId, String expectedFingerprint) {
        String id = LandIdValidator.normalize(landId);
        if (worldName == null || worldName.isBlank()) {
            throw new IllegalArgumentException("World name is required");
        }
        if (regionId == null || !regionId.matches("[a-z0-9_]{3,63}")) {
            throw new IllegalArgumentException("Invalid WorldGuard region ID");
        }
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    WorldGuardRegionMapping existing = find(connection, id).orElse(null);
                    if (existing != null) {
                        if (!existing.worldName().equals(worldName)) {
                            throw new IllegalStateException("Land mapping belongs to another world");
                        }
                        connection.commit();
                        return existing;
                    }
                    try (PreparedStatement insert = connection.prepareStatement("""
                            INSERT INTO land_region_mappings(
                                land_id,world_name,region_id,state,expected_fingerprint)
                            VALUES(?,?,?,'PENDING',?)
                            """)) {
                        insert.setString(1, id);
                        insert.setString(2, worldName);
                        insert.setString(3, regionId);
                        insert.setString(4, expectedFingerprint);
                        insert.executeUpdate();
                    }
                    connection.commit();
                    return new WorldGuardRegionMapping(id, worldName, regionId,
                            WorldGuardRegionMapping.State.PENDING, expectedFingerprint);
                } catch (SQLException | RuntimeException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> markActive(String landId, String expectedFingerprint) {
        String id = LandIdValidator.normalize(landId);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         UPDATE land_region_mappings SET state='ACTIVE',expected_fingerprint=?
                         WHERE land_id=?
                         """)) {
                statement.setString(1, expectedFingerprint);
                statement.setString(2, id);
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("No region mapping exists for land " + id);
                }
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> removePending(String landId) {
        return updateState(landId, "PENDING", true);
    }

    public CompletableFuture<Void> delete(String landId) {
        String id = LandIdValidator.normalize(landId);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "DELETE FROM land_region_mappings WHERE land_id=?")) {
                statement.setString(1, id);
                statement.executeUpdate();
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    private CompletableFuture<Void> updateState(String landId, String state, boolean onlyPending) {
        String id = LandIdValidator.normalize(landId);
        return database.supplyAsync(() -> {
            String sql = onlyPending
                    ? "DELETE FROM land_region_mappings WHERE land_id=? AND state=?"
                    : "UPDATE land_region_mappings SET state=? WHERE land_id=?";
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(sql)) {
                if (onlyPending) {
                    statement.setString(1, id);
                    statement.setString(2, "PENDING");
                } else {
                    statement.setString(1, state);
                    statement.setString(2, id);
                }
                if (!onlyPending && statement.executeUpdate() != 1) {
                    throw new SQLException("No region mapping exists for land " + id);
                }
                if (onlyPending) statement.executeUpdate();
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    private Optional<WorldGuardRegionMapping> find(Connection connection, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT land_id,world_name,region_id,state,expected_fingerprint
                FROM land_region_mappings WHERE land_id=?
                """)) {
            statement.setString(1, id);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Optional.of(read(result)) : Optional.empty();
            }
        }
    }

    private WorldGuardRegionMapping read(ResultSet result) throws SQLException {
        return new WorldGuardRegionMapping(result.getString("land_id"),
                result.getString("world_name"), result.getString("region_id"),
                WorldGuardRegionMapping.State.valueOf(result.getString("state").toUpperCase(Locale.ROOT)),
                result.getString("expected_fingerprint"));
    }
}
