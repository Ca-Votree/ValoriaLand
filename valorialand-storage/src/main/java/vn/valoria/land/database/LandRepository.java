package vn.valoria.land.database;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.LandIdValidator;
import vn.valoria.land.api.model.LandPricing;
import vn.valoria.land.api.model.LandStatus;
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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Async CRUD repository for land records and their minor-unit prices. */
public final class LandRepository {
    private final AsyncDatabase database;
    private final Cache<String, Land> cache;

    public LandRepository(AsyncDatabase database) {
        this(database, 10_000, Duration.ofMinutes(5));
    }

    public LandRepository(AsyncDatabase database, long maximumSize, Duration ttl) {
        this.database = database;
        this.cache = Caffeine.newBuilder().maximumSize(maximumSize).expireAfterWrite(ttl).build();
    }

    public CompletableFuture<Optional<Land>> findById(String landId) {
        String id = LandIdValidator.normalize(landId);
        Land cached = cache.getIfPresent(id);
        if (cached != null) return CompletableFuture.completedFuture(Optional.of(cached));
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT l.*, p.rental_price_minor, p.sale_price_minor,
                             p.land_id AS pricing_land_id
                         FROM lands l LEFT JOIN land_pricing p ON p.land_id=l.id
                         WHERE LOWER(l.id)=?
                         """)) {
                statement.setString(1, id);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) return Optional.empty();
                    Land land = readLand(result);
                    cache.put(id, land);
                    return Optional.of(land);
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<List<Land>> findAll(int page, int pageSize) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, pageSize), 500);
        return database.supplyAsync(() -> {
            List<Land> lands = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT l.*, p.rental_price_minor, p.sale_price_minor,
                             p.land_id AS pricing_land_id
                         FROM lands l LEFT JOIN land_pricing p ON p.land_id=l.id
                         ORDER BY l.id LIMIT ? OFFSET ?
                         """)) {
                statement.setInt(1, safeSize);
                statement.setInt(2, (safePage - 1) * safeSize);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        Land land = readLand(result);
                        cache.put(land.id(), land);
                        lands.add(land);
                    }
                }
                return List.copyOf(lands);
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Land> save(Land land) {
        String id = LandIdValidator.normalize(land.id());
        Land canonical = new Land(id, land.name(), land.type().toLowerCase(Locale.ROOT),
                land.status(), land.worldId(), land.worldName(), land.area(), land.pricing());
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    boolean exists = exists(connection, id);
                    if (exists) {
                        try (PreparedStatement statement = connection.prepareStatement("""
                                UPDATE lands SET name=?,type=?,status=?,world_id=?,world_name=?,area=?,
                                    rental_price=?,sale_price=? WHERE LOWER(id)=?
                                """)) {
                            bindLand(statement, canonical);
                            statement.setString(9, id);
                            statement.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement statement = connection.prepareStatement("""
                                INSERT INTO lands(id,name,type,status,world_id,world_name,area,
                                    rental_price,sale_price)
                                VALUES(?,?,?,?,?,?,?,?,?)
                                """)) {
                            statement.setString(1, canonical.id());
                            statement.setString(2, canonical.name());
                            statement.setString(3, canonical.type());
                            statement.setString(4, canonical.status().name());
                            statement.setString(5, canonical.worldId() == null
                                    ? null : canonical.worldId().toString());
                            statement.setString(6, canonical.worldName());
                            statement.setLong(7, canonical.area());
                            statement.setDouble(8, canonical.rentalPrice());
                            statement.setDouble(9, canonical.salePrice());
                            statement.executeUpdate();
                        }
                    }
                    upsertPricing(connection, canonical);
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

    public CompletableFuture<Boolean> delete(String landId) {
        String id = LandIdValidator.normalize(landId);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    for (String table : List.of("land_pricing", "land_geometry", "land_spawns",
                            "land_active_contracts", "land_members", "land_transfers", "rentals",
                            "ownerships")) {
                        deleteByLandId(connection, table, id);
                    }
                    int removed;
                    try (PreparedStatement land = connection.prepareStatement(
                            "DELETE FROM lands WHERE LOWER(id)=?")) {
                        land.setString(1, id);
                        removed = land.executeUpdate();
                    }
                    connection.commit();
                    cache.invalidate(id);
                    return removed > 0;
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    public void invalidate(String landId) {
        cache.invalidate(LandIdValidator.normalize(landId));
    }

    public void invalidateAll() {
        cache.invalidateAll();
    }

    private Land readLand(ResultSet result) throws SQLException {
        long rentalMinor = result.getLong("rental_price_minor");
        boolean rentalMissing = result.wasNull();
        long saleMinor = result.getLong("sale_price_minor");
        boolean saleMissing = result.wasNull();
        boolean hasPricingRecord = result.getString("pricing_land_id") != null;
        Money rentalPrice;
        Money salePrice;
        if (!hasPricingRecord && rentalMissing && saleMissing) {
            rentalPrice = Money.ofMinorUnits(toMinorUnits(result.getDouble("rental_price")));
            salePrice = Money.ofMinorUnits(toMinorUnits(result.getDouble("sale_price")));
        } else {
            rentalPrice = rentalMissing ? null : Money.ofMinorUnits(rentalMinor);
            salePrice = saleMissing ? null : Money.ofMinorUnits(saleMinor);
        }
        String worldIdValue = result.getString("world_id");
        return new Land(result.getString("id"), result.getString("name"), result.getString("type"),
                LandStatus.valueOf(result.getString("status")),
                worldIdValue == null ? null : UUID.fromString(worldIdValue),
                result.getString("world_name"), result.getLong("area"),
                new LandPricing(rentalPrice, salePrice));
    }

    private long toMinorUnits(double amount) throws SQLException {
        if (!Double.isFinite(amount) || amount < 0 || amount > Long.MAX_VALUE / 100.0) {
            throw new SQLException("Legacy land price is outside the supported money range");
        }
        return Math.round(amount * 100.0);
    }

    private boolean exists(Connection connection, String id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM lands WHERE LOWER(id)=?")) {
            statement.setString(1, id);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private void deleteByLandId(Connection connection, String table, String id) throws SQLException {
        if (!List.of("land_pricing", "land_geometry", "land_spawns", "land_active_contracts",
                "land_members", "land_transfers", "rentals", "ownerships").contains(table)) {
            throw new IllegalArgumentException("Unsupported land relation: " + table);
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM " + table + " WHERE LOWER(land_id)=?")) {
            statement.setString(1, id);
            statement.executeUpdate();
        }
    }

    private void bindLand(PreparedStatement statement, Land land) throws SQLException {
        statement.setString(1, land.name());
        statement.setString(2, land.type());
        statement.setString(3, land.status().name());
        statement.setString(4, land.worldId() == null ? null : land.worldId().toString());
        statement.setString(5, land.worldName());
        statement.setLong(6, land.area());
        statement.setDouble(7, land.rentalPrice());
        statement.setDouble(8, land.salePrice());
    }

    private void upsertPricing(Connection connection, Land land) throws SQLException {
        String sql = """
                UPDATE land_pricing SET rental_price_minor=?,sale_price_minor=? WHERE land_id=?
                """;
        int changed;
        try (PreparedStatement update = connection.prepareStatement(sql)) {
            setMoney(update, 1, land.pricing().rentalOverride());
            setMoney(update, 2, land.pricing().saleOverride());
            update.setString(3, land.id());
            changed = update.executeUpdate();
        }
        if (changed == 0) {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO land_pricing(land_id,rental_price_minor,sale_price_minor)
                    VALUES(?,?,?)
                    """)) {
                insert.setString(1, land.id());
                setMoney(insert, 2, land.pricing().rentalOverride());
                setMoney(insert, 3, land.pricing().saleOverride());
                insert.executeUpdate();
            }
        }
    }

    private void setMoney(PreparedStatement statement, int index, Money money) throws SQLException {
        if (money == null) {
            statement.setNull(index, java.sql.Types.BIGINT);
        } else {
            statement.setLong(index, money.minorUnits());
        }
    }
}
