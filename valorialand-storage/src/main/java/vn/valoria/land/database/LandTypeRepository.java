package vn.valoria.land.database;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import vn.valoria.land.api.model.LandType;
import vn.valoria.land.api.model.Money;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Async CRUD repository for immutable land type defaults. */
public final class LandTypeRepository {
    private final AsyncDatabase database;
    private final Cache<String, LandType> cache;

    public LandTypeRepository(AsyncDatabase database) {
        this(database, 256, Duration.ofMinutes(5));
    }

    public LandTypeRepository(AsyncDatabase database, long maximumSize, Duration ttl) {
        this.database = database;
        this.cache = Caffeine.newBuilder().maximumSize(maximumSize).expireAfterWrite(ttl).build();
    }

    public CompletableFuture<Optional<LandType>> findById(String typeId) {
        String id = normalize(typeId);
        LandType cached = cache.getIfPresent(id);
        if (cached != null) return CompletableFuture.completedFuture(Optional.of(cached));
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT type_id,display_name,rental_price_minor,sale_price_minor
                         FROM land_types WHERE type_id=?
                         """)) {
                statement.setString(1, id);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) return Optional.empty();
                    LandType type = readType(result);
                    cache.put(id, type);
                    return Optional.of(type);
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<LandType>> findAll() {
        return database.supplyAsync(() -> {
            List<LandType> types = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT type_id,display_name,rental_price_minor,sale_price_minor
                         FROM land_types ORDER BY type_id
                         """);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    LandType type = readType(result);
                    cache.put(type.id(), type);
                    types.add(type);
                }
                return List.copyOf(types);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<LandType> save(LandType type) {
        String id = normalize(type.id());
        LandType canonical = new LandType(id, type.displayName(), type.rentalPrice(), type.salePrice());
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    int changed;
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE land_types SET display_name=?,rental_price_minor=?,sale_price_minor=?
                            WHERE type_id=?
                            """)) {
                        update.setString(1, canonical.displayName());
                        update.setLong(2, canonical.rentalPrice().minorUnits());
                        update.setLong(3, canonical.salePrice().minorUnits());
                        update.setString(4, canonical.id());
                        changed = update.executeUpdate();
                    }
                    if (changed == 0) {
                        try (PreparedStatement insert = connection.prepareStatement("""
                                INSERT INTO land_types(type_id,config_json,display_name,
                                    rental_price_minor,sale_price_minor)
                                VALUES(?, '{}', ?, ?, ?)
                                """)) {
                            insert.setString(1, canonical.id());
                            insert.setString(2, canonical.displayName());
                            insert.setLong(3, canonical.rentalPrice().minorUnits());
                            insert.setLong(4, canonical.salePrice().minorUnits());
                            insert.executeUpdate();
                        }
                    }
                    connection.commit();
                    cache.put(id, canonical);
                    return canonical;
                } catch (SQLException | RuntimeException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Boolean> delete(String typeId) {
        String id = normalize(typeId);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "DELETE FROM land_types WHERE type_id=?")) {
                statement.setString(1, id);
                boolean removed = statement.executeUpdate() > 0;
                cache.invalidate(id);
                return removed;
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public void invalidate(String typeId) {
        cache.invalidate(normalize(typeId));
    }

    public void invalidateAll() {
        cache.invalidateAll();
    }

    private LandType readType(ResultSet result) throws SQLException {
        String id = result.getString("type_id");
        String displayName = result.getString("display_name");
        if (displayName == null || displayName.isBlank()) displayName = id;
        return new LandType(id, displayName,
                Money.ofMinorUnits(result.getLong("rental_price_minor")),
                Money.ofMinorUnits(result.getLong("sale_price_minor")));
    }

    private String normalize(String typeId) {
        if (typeId == null) throw new IllegalArgumentException("Land type id is required");
        String normalized = typeId.trim().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9_-]{3,64}")) {
            throw new IllegalArgumentException("Invalid land type id");
        }
        return normalized;
    }
}
