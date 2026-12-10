package vn.valoria.land.database;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.LandIdValidator;
import vn.valoria.land.api.model.LandPricing;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.api.model.Location3D;
import vn.valoria.land.api.model.LockPhase;
import vn.valoria.land.api.model.Money;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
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
                             p.land_id AS pricing_land_id,
                             s.world_name AS spawn_world, s.x AS spawn_x, s.y AS spawn_y,
                             s.z AS spawn_z, s.yaw AS spawn_yaw, s.pitch AS spawn_pitch
                         FROM lands l
                         LEFT JOIN land_pricing p ON p.land_id=l.id
                         LEFT JOIN land_spawns s ON s.land_id=l.id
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
                             p.land_id AS pricing_land_id,
                             s.world_name AS spawn_world, s.x AS spawn_x, s.y AS spawn_y,
                             s.z AS spawn_z, s.yaw AS spawn_yaw, s.pitch AS spawn_pitch
                         FROM lands l
                         LEFT JOIN land_pricing p ON p.land_id=l.id
                         LEFT JOIN land_spawns s ON s.land_id=l.id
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
        Instant now = Instant.now();
        Land canonical = new Land(id, land.name(), land.type().toLowerCase(Locale.ROOT),
                land.status(), land.lockPhase(), land.previousStatus(),
                land.worldId(), land.worldName(), land.area(),
                land.minY(), land.maxY(), land.pricing(), land.spawn(),
                land.createdBy(),
                land.createdAt() == null || land.createdAt().equals(Instant.EPOCH) ? now : land.createdAt(),
                now,
                land.enabled());
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    boolean exists = exists(connection, id);
                    if (exists) {
                        try (PreparedStatement statement = connection.prepareStatement("""
                                UPDATE lands SET name=?,type=?,status=?,world_id=?,world_name=?,area=?,
                                    rental_price=?,sale_price=?,min_y=?,max_y=?,lock_phase=?,
                                    previous_status=?,updated_at=?,enabled=?
                                WHERE LOWER(id)=?
                                """)) {
                            bindLand(statement, canonical);
                            statement.setString(15, id);
                            statement.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement statement = connection.prepareStatement("""
                                INSERT INTO lands(id,name,type,status,world_id,world_name,area,
                                    rental_price,sale_price,min_y,max_y,lock_phase,previous_status,
                                    created_by,created_at,updated_at,enabled)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                                """)) {
                            statement.setString(1, canonical.id());
                            statement.setString(2, canonical.name());
                            statement.setString(3, canonical.type());
                            statement.setString(4, canonical.status().name());
                            statement.setString(5, canonical.worldId() == null ? null : canonical.worldId().toString());
                            statement.setString(6, canonical.worldName());
                            statement.setLong(7, canonical.area());
                            statement.setDouble(8, canonical.rentalPrice());
                            statement.setDouble(9, canonical.salePrice());
                            statement.setInt(10, canonical.minY());
                            statement.setInt(11, canonical.maxY());
                            statement.setString(12, canonical.lockPhase().name());
                            statement.setString(13, canonical.previousStatus() == null ? null : canonical.previousStatus().name());
                            statement.setString(14, canonical.createdBy() == null ? null : canonical.createdBy().toString());
                            statement.setLong(15, canonical.createdAt().toEpochMilli());
                            statement.setLong(16, canonical.updatedAt().toEpochMilli());
                            statement.setBoolean(17, canonical.enabled());
                            statement.executeUpdate();
                        }
                    }
                    upsertPricing(connection, canonical);
                    upsertSpawn(connection, canonical);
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
                    for (String table : List.of("land_pricing", "land_geometry", "land_geometry_points",
                            "land_spawns", "land_active_contracts", "land_members", "land_transfers",
                            "rentals", "ownerships", "land_block_rules", "land_block_counters", "sale_signs")) {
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

    public long cacheSize() {
        return cache.estimatedSize();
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
        String lockPhaseRaw = result.getString("lock_phase");
        LockPhase lockPhase = lockPhaseRaw == null || lockPhaseRaw.isBlank()
                ? LockPhase.NONE : LockPhase.valueOf(lockPhaseRaw);
        String prevRaw = result.getString("previous_status");
        LandStatus previousStatus = prevRaw == null || prevRaw.isBlank() ? null : LandStatus.valueOf(prevRaw);
        String spawnWorld = result.getString("spawn_world");
        Optional<Location3D> spawn = spawnWorld == null ? Optional.empty()
                : Optional.of(new Location3D(spawnWorld, result.getDouble("spawn_x"),
                result.getDouble("spawn_y"), result.getDouble("spawn_z"),
                result.getFloat("spawn_yaw"), result.getFloat("spawn_pitch")));
        String createdByRaw = result.getString("created_by");
        UUID createdBy = createdByRaw == null || createdByRaw.isBlank() ? null : UUID.fromString(createdByRaw);
        return new Land(result.getString("id"), result.getString("name"), result.getString("type"),
                LandStatus.valueOf(result.getString("status")), lockPhase, previousStatus,
                worldIdValue == null ? null : UUID.fromString(worldIdValue),
                result.getString("world_name"), result.getLong("area"),
                result.getInt("min_y"), result.getInt("max_y"),
                new LandPricing(rentalPrice, salePrice), spawn, createdBy,
                Instant.ofEpochMilli(result.getLong("created_at")),
                Instant.ofEpochMilli(result.getLong("updated_at")),
                result.getBoolean("enabled"));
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
        if (!List.of("land_pricing", "land_geometry", "land_geometry_points", "land_spawns",
                "land_active_contracts", "land_members", "land_transfers", "rentals",
                "ownerships", "land_block_rules", "land_block_counters", "sale_signs").contains(table)) {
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
        statement.setInt(9, land.minY());
        statement.setInt(10, land.maxY());
        statement.setString(11, land.lockPhase().name());
        statement.setString(12, land.previousStatus() == null ? null : land.previousStatus().name());
        statement.setLong(13, land.updatedAt().toEpochMilli());
        statement.setBoolean(14, land.enabled());
    }

    private void upsertPricing(Connection connection, Land land) throws SQLException {
        String sql = "UPDATE land_pricing SET rental_price_minor=?,sale_price_minor=? WHERE land_id=?";
        int changed;
        try (PreparedStatement update = connection.prepareStatement(sql)) {
            setMoney(update, 1, land.pricing().rentalOverride());
            setMoney(update, 2, land.pricing().saleOverride());
            update.setString(3, land.id());
            changed = update.executeUpdate();
        }
        if (changed == 0) {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO land_pricing(land_id,rental_price_minor,sale_price_minor) VALUES(?,?,?)")) {
                insert.setString(1, land.id());
                setMoney(insert, 2, land.pricing().rentalOverride());
                setMoney(insert, 3, land.pricing().saleOverride());
                insert.executeUpdate();
            }
        }
    }

    private void upsertSpawn(Connection connection, Land land) throws SQLException {
        if (land.spawn().isEmpty()) return;
        Location3D spawn = land.spawn().get();
        int updated;
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE land_spawns SET world_name=?,x=?,y=?,z=?,yaw=?,pitch=? WHERE land_id=?")) {
            update.setString(1, spawn.worldName());
            update.setDouble(2, spawn.x());
            update.setDouble(3, spawn.y());
            update.setDouble(4, spawn.z());
            update.setFloat(5, spawn.yaw());
            update.setFloat(6, spawn.pitch());
            update.setString(7, land.id());
            updated = update.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO land_spawns(land_id,world_name,x,y,z,yaw,pitch) VALUES(?,?,?,?,?,?,?)")) {
                insert.setString(1, land.id());
                insert.setString(2, spawn.worldName());
                insert.setDouble(3, spawn.x());
                insert.setDouble(4, spawn.y());
                insert.setDouble(5, spawn.z());
                insert.setFloat(6, spawn.yaw());
                insert.setFloat(7, spawn.pitch());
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
