package vn.valoria.land.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

public final class BlockRulesRepository {
    private static final int UPDATE_LOCK_COUNT = 64;

    private final AsyncDatabase database;
    private final Object[] updateLocks = new Object[UPDATE_LOCK_COUNT];

    public BlockRulesRepository(AsyncDatabase database) {
        this.database = database;
        for (int i = 0; i < UPDATE_LOCK_COUNT; i++) {
            updateLocks[i] = new Object();
        }
    }

    public CompletableFuture<Map<String, String>> loadAllLandRules() {
        return database.supplyAsync(() -> {
            Map<String, String> rules = new HashMap<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement("SELECT land_id, patterns_json FROM land_block_rules");
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    rules.put(rs.getString("land_id"), rs.getString("patterns_json"));
                }
                return Map.copyOf(rules);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Optional<String>> loadLandRules(String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT patterns_json FROM land_block_rules WHERE land_id=?")) {
                stmt.setString(1, landId);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? Optional.of(rs.getString("patterns_json")) : Optional.empty();
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> saveLandRules(String landId, String patternsJson) {
        return database.supplyAsync(() -> {
            long now = Instant.now().toEpochMilli();
            try (Connection connection = database.getConnection()) {
                int updated;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE land_block_rules SET patterns_json=?, updated_at=? WHERE land_id=?")) {
                    update.setString(1, patternsJson);
                    update.setLong(2, now);
                    update.setString(3, landId);
                    updated = update.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO land_block_rules(land_id, patterns_json, updated_at) VALUES(?,?,?)")) {
                        insert.setString(1, landId);
                        insert.setString(2, patternsJson);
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

    public CompletableFuture<Void> updateLandRules(
            String landId, Function<Optional<String>, String> transformation) {
        return database.supplyAsync(() -> {
            Object lock = updateLocks[(landId.hashCode() & Integer.MAX_VALUE) % UPDATE_LOCK_COUNT];
            synchronized (lock) {
                try (Connection connection = database.getConnection()) {
                    boolean autoCommit = connection.getAutoCommit();
                    if (autoCommit) connection.setAutoCommit(false);
                    try {
                        Optional<String> current;
                        try (PreparedStatement select = connection.prepareStatement(
                                "SELECT patterns_json FROM land_block_rules WHERE land_id=?")) {
                            select.setString(1, landId);
                            try (ResultSet rs = select.executeQuery()) {
                                current = rs.next() ? Optional.of(rs.getString("patterns_json")) : Optional.empty();
                            }
                        }
                        String updatedRules = transformation.apply(current);
                        long now = Instant.now().toEpochMilli();
                        int updated;
                        try (PreparedStatement update = connection.prepareStatement(
                                "UPDATE land_block_rules SET patterns_json=?, updated_at=? WHERE land_id=?")) {
                            update.setString(1, updatedRules);
                            update.setLong(2, now);
                            update.setString(3, landId);
                            updated = update.executeUpdate();
                        }
                        if (updated == 0) {
                            try (PreparedStatement insert = connection.prepareStatement(
                                    "INSERT INTO land_block_rules(land_id, patterns_json, updated_at) VALUES(?,?,?)")) {
                                insert.setString(1, landId);
                                insert.setString(2, updatedRules);
                                insert.setLong(3, now);
                                insert.executeUpdate();
                            }
                        }
                        connection.commit();
                    } catch (SQLException | RuntimeException exception) {
                        connection.rollback();
                        throw exception;
                    } finally {
                        if (autoCommit) connection.setAutoCommit(true);
                    }
                    return null;
                } catch (SQLException exception) {
                    throw new CompletionException(exception);
                }
            }
        });
    }

    public CompletableFuture<Void> deleteLandRules(String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement("DELETE FROM land_block_rules WHERE land_id=?")) {
                stmt.setString(1, landId);
                stmt.executeUpdate();
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Map<String, Map<String, Long>>> loadAllCounters() {
        return database.supplyAsync(() -> {
            Map<String, Map<String, Long>> counters = new HashMap<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "SELECT land_id, block_key, amount FROM land_block_counters");
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    counters.computeIfAbsent(rs.getString("land_id"), ignored -> new HashMap<>())
                            .put(rs.getString("block_key"), rs.getLong("amount"));
                }
                return counters;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> saveCounter(String landId, String blockKey, long amount) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                if (amount <= 0) {
                    try (PreparedStatement del = connection.prepareStatement(
                            "DELETE FROM land_block_counters WHERE land_id=? AND block_key=?")) {
                        del.setString(1, landId);
                        del.setString(2, blockKey);
                        del.executeUpdate();
                    }
                    return null;
                }
                int updated;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE land_block_counters SET amount=? WHERE land_id=? AND block_key=?")) {
                    update.setLong(1, amount);
                    update.setString(2, landId);
                    update.setString(3, blockKey);
                    updated = update.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO land_block_counters(land_id, block_key, amount) VALUES(?,?,?)")) {
                        insert.setString(1, landId);
                        insert.setString(2, blockKey);
                        insert.setLong(3, amount);
                        insert.executeUpdate();
                    }
                }
                return null;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Void> replaceCountersForLand(String landId, Map<String, Long> newCounters) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement del = connection.prepareStatement(
                            "DELETE FROM land_block_counters WHERE land_id=?")) {
                        del.setString(1, landId);
                        del.executeUpdate();
                    }
                    try (PreparedStatement ins = connection.prepareStatement(
                            "INSERT INTO land_block_counters(land_id, block_key, amount) VALUES(?,?,?)")) {
                        for (Map.Entry<String, Long> entry : newCounters.entrySet()) {
                            if (entry.getValue() > 0) {
                                ins.setString(1, landId);
                                ins.setString(2, entry.getKey());
                                ins.setLong(3, entry.getValue());
                                ins.addBatch();
                            }
                        }
                        ins.executeBatch();
                    }
                    connection.commit();
                    return null;
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }
}
