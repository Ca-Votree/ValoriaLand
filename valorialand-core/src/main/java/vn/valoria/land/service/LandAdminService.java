package vn.valoria.land.service;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.event.LandCreateEvent;
import vn.valoria.land.api.event.LandDeleteEvent;
import vn.valoria.land.api.event.PreLandCreateEvent;
import vn.valoria.land.api.event.PreLandDeleteEvent;
import vn.valoria.land.api.model.GeometryType;
import vn.valoria.land.api.model.IllegalStateTransitionException;
import vn.valoria.land.api.model.LandGeometry;
import vn.valoria.land.api.model.LandIdValidator;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.api.model.Location3D;
import vn.valoria.land.api.model.LockPhase;
import vn.valoria.land.api.model.LandStateMachine;
import vn.valoria.land.api.model.Money;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.geometry.PolygonGeometry;
import vn.valoria.land.geometry.RectangleGeometry;
import vn.valoria.land.geometry.SpatialIndex;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.util.Sync;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class LandAdminService {
    public record Result(boolean success, String messageKey) {}

    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final SpatialIndex spatialIndex;
    private final ConfigManager configManager;
    private volatile RegionSyncPort regionSyncPort = RegionSyncPort.NOOP;
    private volatile java.util.function.Consumer<String> cacheRefreshHook = id -> {};

    public LandAdminService(JavaPlugin plugin, DatabaseManager database,
                            SpatialIndex spatialIndex, ConfigManager configManager) {
        this.plugin = plugin;
        this.database = database;
        this.spatialIndex = spatialIndex;
        this.configManager = configManager;
    }

    public void setRegionSyncPort(RegionSyncPort regionSyncPort) {
        this.regionSyncPort = regionSyncPort == null ? RegionSyncPort.NOOP : regionSyncPort;
    }

    public void setCacheRefreshHook(java.util.function.Consumer<String> cacheRefreshHook) {
        this.cacheRefreshHook = cacheRefreshHook == null ? id -> {} : cacheRefreshHook;
    }

    public CompletableFuture<Result> create(String landId, UUID worldId, RectangleGeometry geometry) {
        return create(landId, worldId, (LandGeometry) geometry, null);
    }

    public CompletableFuture<Result> create(String landId, UUID worldId, LandGeometry geometry, UUID createdBy) {
        String id;
        try {
            id = LandIdValidator.normalize(landId);
        } catch (IllegalArgumentException exception) {
            return CompletableFuture.completedFuture(new Result(false, "admin.invalid_id"));
        }
        return checkPreCreate(createdBy, id, geometry.getWorldName()).thenCompose(allowed -> {
            if (!allowed) {
                return CompletableFuture.completedFuture(new Result(false, "general.no_permission"));
            }
            return database.supplyAsync(() -> {
                if (!spatialIndex.findOverlapping(geometry, id).isEmpty()) {
                    return new Result(false, "admin.geometry_overlap");
                }
                try (Connection connection = database.getConnection()) {
                    connection.setAutoCommit(false);
                    try {
                        try (PreparedStatement exists = connection.prepareStatement(
                                "SELECT 1 FROM lands WHERE LOWER(id)=?")) {
                            exists.setString(1, id);
                            try (ResultSet rs = exists.executeQuery()) {
                                if (rs.next()) return new Result(false, "admin.land_exists");
                            }
                        }
                        try (PreparedStatement statement = connection.prepareStatement("""
                                SELECT land_id,geometry_type,min_x,max_x,min_y,max_y,min_z,max_z FROM land_geometry
                                WHERE world_name=?
                                """)) {
                            statement.setString(1, geometry.getWorldName());
                            try (ResultSet rs = statement.executeQuery()) {
                                while (rs.next()) {
                                    LandGeometry existing = readGeometry(connection, rs, geometry.getWorldName());
                                    if (existing != null && geometry.intersects(existing)) {
                                        connection.rollback();
                                        return new Result(false, "admin.geometry_overlap");
                                    }
                                }
                            }
                        }
                        long now = Instant.now().toEpochMilli();
                        var bounds = geometry.getBounds();
                        try (PreparedStatement land = connection.prepareStatement("""
                                INSERT INTO lands(id,name,type,status,world_id,world_name,area,
                                    rental_price,sale_price,rental_duration_days,rental_deposit,
                                    min_y,max_y,lock_phase,created_by,created_at,updated_at,enabled)
                                VALUES(?,?,?,'AVAILABLE',?,?,?,0,0,30,0,?,?,'NONE',?,?,?,TRUE)
                                """);
                             PreparedStatement geomStmt = connection.prepareStatement("""
                                INSERT INTO land_geometry(land_id,geometry_type,world_name,
                                    min_x,max_x,min_y,max_y,min_z,max_z)
                                VALUES(?,?,?,?,?,?,?,?,?)
                                """)) {
                            land.setString(1, id);
                            land.setString(2, id);
                            land.setString(3, "residential");
                            land.setString(4, worldId == null ? null : worldId.toString());
                            land.setString(5, geometry.getWorldName());
                            land.setLong(6, geometry.getBlockArea());
                            land.setInt(7, geometry.getMinY());
                            land.setInt(8, geometry.getMaxY());
                            land.setString(9, createdBy == null ? null : createdBy.toString());
                            land.setLong(10, now);
                            land.setLong(11, now);
                            land.executeUpdate();

                            geomStmt.setString(1, id);
                            geomStmt.setString(2, geometry.getType().name());
                            geomStmt.setString(3, geometry.getWorldName());
                            geomStmt.setInt(4, bounds.minX());
                            geomStmt.setInt(5, bounds.maxX());
                            geomStmt.setInt(6, geometry.getMinY());
                            geomStmt.setInt(7, geometry.getMaxY());
                            geomStmt.setInt(8, bounds.minZ());
                            geomStmt.setInt(9, bounds.maxZ());
                            geomStmt.executeUpdate();
                        }
                        if (geometry instanceof PolygonGeometry polygon) {
                            try (PreparedStatement pt = connection.prepareStatement(
                                    "INSERT INTO land_geometry_points(land_id,point_index,x,z) VALUES(?,?,?,?)")) {
                                List<PolygonGeometry.Point> pts = polygon.vertices();
                                for (int i = 0; i < pts.size(); i++) {
                                    pt.setString(1, id);
                                    pt.setInt(2, i);
                                    pt.setInt(3, pts.get(i).x());
                                    pt.setInt(4, pts.get(i).z());
                                    pt.addBatch();
                                }
                                pt.executeBatch();
                            }
                        }
                        try (PreparedStatement price = connection.prepareStatement("""
                                INSERT INTO land_pricing(land_id,rental_price_minor,sale_price_minor)
                                VALUES(?,NULL,NULL)
                                """)) {
                            price.setString(1, id);
                            price.executeUpdate();
                        }
                        recordHistory(connection, id, createdBy, "CREATE", "area=" + geometry.getBlockArea());
                        connection.commit();
                        spatialIndex.put(id, geometry);
                        return new Result(true, "admin.land_created");
                    } catch (SQLException exception) {
                        connection.rollback();
                        if (isUniqueConstraintViolation(exception)) {
                            return new Result(false, "admin.land_exists");
                        }
                        throw exception;
                    }
                } catch (SQLException exception) {
                    plugin.getLogger().warning("Create land failed: " + exception.getMessage());
                    throw new CompletionException(exception);
                }
            }).thenCompose(res -> {
                if (!res.success()) return CompletableFuture.completedFuture(res);
                cacheRefreshHook.accept(id);
                return regionSyncPort.syncLand(id).handle((synced, err) -> err == null && Boolean.TRUE.equals(synced))
                        .thenCompose(synced -> {
                            if (!synced) {
                                return rollbackFailedCreate(id).thenApply(ignored -> new Result(false, "admin.wg_sync_failed"));
                            }
                            firePostCreate(id, geometry.getWorldName());
                            return CompletableFuture.completedFuture(res);
                        });
            });
        });
    }

    public CompletableFuture<Result> createForAdmin(Player actor, String landId, UUID worldId,
                                                     LandGeometry geometry) {
        return Sync.main(plugin, () -> actor != null && actor.isOnline()
                        && actor.hasPermission("valorialand.admin.create"))
                .thenCompose(allowed -> allowed
                        ? create(landId, worldId, geometry, actor.getUniqueId())
                        : CompletableFuture.completedFuture(new Result(false, "general.no_permission")));
    }

    public CompletableFuture<Result> editForAdmin(Player actor, String landId,
                                                   String property, String value) {
        return Sync.main(plugin, () -> actor != null && actor.isOnline()
                        && actor.hasPermission("valorialand.admin.edit"))
                .thenCompose(allowed -> {
                    if (!allowed) return CompletableFuture.completedFuture(
                            new Result(false, "general.no_permission"));
                    if (property == null || value == null || value.length() > 128) {
                        return CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
                    }
                    try {
                        return switch (property.toLowerCase(Locale.ROOT)) {
                            case "name" -> setName(landId, value);
                            case "rent-price" -> setPrice(landId, parseNonNegative(value), false);
                            case "sale-price" -> setPrice(landId, parseNonNegative(value), true);
                            case "duration" -> {
                                int days = Integer.parseInt(value);
                                yield days >= 1 && days <= 3650 ? setDuration(landId, days)
                                        : CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
                            }
                            case "deposit" -> setDeposit(landId, parseNonNegative(value));
                            case "type" -> setType(landId, value);
                            case "enabled" -> Boolean.parseBoolean(value) || "false".equalsIgnoreCase(value)
                                    ? setEnabled(landId, Boolean.parseBoolean(value))
                                    : CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
                            case "maintenance" -> Boolean.parseBoolean(value) || "false".equalsIgnoreCase(value)
                                    ? setMaintenance(landId, Boolean.parseBoolean(value))
                                    : CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
                            default -> CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
                        };
                    } catch (NumberFormatException exception) {
                        return CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
                    }
                });
    }

    private double parseNonNegative(String raw) {
        double value = Double.parseDouble(raw);
        if (!Double.isFinite(value) || value < 0) throw new NumberFormatException("value out of range");
        return value;
    }

    private LandGeometry readGeometry(Connection connection, ResultSet rs, String worldName) throws SQLException {
        String type = rs.getString("geometry_type");
        int minY = rs.getInt("min_y");
        int maxY = rs.getInt("max_y");
        if (GeometryType.POLYGON.name().equalsIgnoreCase(type)) {
            String existingId = rs.getString("land_id");
            List<PolygonGeometry.Point> pts = new java.util.ArrayList<>();
            try (PreparedStatement pStmt = connection.prepareStatement(
                    "SELECT x,z FROM land_geometry_points WHERE land_id=? ORDER BY point_index ASC")) {
                pStmt.setString(1, existingId);
                try (ResultSet prs = pStmt.executeQuery()) {
                    while (prs.next()) {
                        pts.add(new PolygonGeometry.Point(prs.getInt("x"), prs.getInt("z")));
                    }
                }
            }
            if (pts.size() >= 3) {
                return new PolygonGeometry(worldName, minY, maxY, pts);
            }
        }
        return new RectangleGeometry(worldName, rs.getInt("min_x"), rs.getInt("max_x"),
                minY, maxY, rs.getInt("min_z"), rs.getInt("max_z"));
    }

    private boolean isUniqueConstraintViolation(SQLException exception) {
        String state = exception.getSQLState();
        return exception.getErrorCode() == 19
                || exception.getErrorCode() == 1062
                || "23505".equals(state)
                || "23000".equals(state);
    }

    public CompletableFuture<Result> delete(String landId) {
        String id = landId.toLowerCase(Locale.ROOT);
        return checkPreDelete(id).thenCompose(allowed -> {
            if (!allowed) {
                return CompletableFuture.completedFuture(new Result(false, "general.no_permission"));
            }
            return database.supplyAsync(() -> {
                try (Connection connection = database.getConnection()) {
                    if (!landExists(connection, id)) {
                        return new Result(false, "general.unknown_land");
                    }
                    if (hasActiveContract(connection, id)) {
                        return new Result(false, "admin.land_active");
                    }
                    return null;
                } catch (SQLException exception) {
                    plugin.getLogger().warning("Delete land check failed: " + exception.getMessage());
                    throw new CompletionException(exception);
                }
            }).thenCompose(preCheck -> {
                if (preCheck != null) return CompletableFuture.completedFuture(preCheck);
                return regionSyncPort.deleteLandRegion(id)
                        .handle((ok, err) -> err == null)
                        .thenCompose(wgOk -> {
                            if (!wgOk) {
                                return CompletableFuture.completedFuture(new Result(false, "admin.wg_sync_failed"));
                            }
                            return deleteFromDatabase(id).thenApply(res -> {
                                if (res.success()) {
                                    cacheRefreshHook.accept(id);
                                    firePostDelete(id);
                                }
                                return res;
                            });
                        });
            });
        });
    }

    private CompletableFuture<Result> deleteFromDatabase(String id) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (!landExists(connection, id)) {
                        connection.rollback();
                        return new Result(false, "general.unknown_land");
                    }
                    if (hasActiveContract(connection, id)) {
                        connection.rollback();
                        return new Result(false, "admin.land_active");
                    }
                    for (String table : List.of("land_members", "land_active_contracts", "land_geometry",
                            "land_geometry_points", "land_spawns", "land_pricing", "rentals",
                            "ownerships", "land_transfers", "land_block_rules", "land_block_counters",
                            "sale_signs")) {
                        deleteByLandId(connection, table, id);
                    }
                    try (PreparedStatement deleteLand = connection.prepareStatement(
                            "DELETE FROM lands WHERE LOWER(id)=?")) {
                        deleteLand.setString(1, id);
                        deleteLand.executeUpdate();
                    }
                    recordHistory(connection, id, null, "DELETE", "");
                    connection.commit();
                    spatialIndex.remove(id);
                    return new Result(true, "admin.land_deleted");
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Delete land failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    private CompletableFuture<Void> rollbackFailedCreate(String id) {
        return database.runAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    for (String table : List.of("land_geometry", "land_geometry_points", "land_pricing")) {
                        deleteByLandId(connection, table, id);
                    }
                    try (PreparedStatement deleteLand = connection.prepareStatement(
                            "DELETE FROM lands WHERE LOWER(id)=?")) {
                        deleteLand.setString(1, id);
                        deleteLand.executeUpdate();
                    }
                    connection.commit();
                    spatialIndex.remove(id);
                } catch (SQLException e) {
                    connection.rollback();
                    throw e;
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("Rollback failed create for " + id + ": " + e.getMessage());
            }
        });
    }

    public CompletableFuture<Result> setName(String landId, String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
        }
        int maxLen = configManager == null ? 48 : configManager.landNameMaxLength();
        String sanitized = MessageService.escapeUserInput(rawName.trim());
        if (sanitized.length() > maxLen) {
            sanitized = sanitized.substring(0, maxLen);
        }
        String finalName = sanitized;
        String id = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "UPDATE lands SET name=?, updated_at=? WHERE LOWER(id)=?")) {
                stmt.setString(1, finalName);
                stmt.setLong(2, Instant.now().toEpochMilli());
                stmt.setString(3, id);
                if (stmt.executeUpdate() == 0) return new Result(false, "general.unknown_land");
                cacheRefreshHook.accept(id);
                return new Result(true, "admin.name_set");
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        });
    }

    public CompletableFuture<Result> setSpawn(String landId, Location3D spawn) {
        String id = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                if (!landExists(connection, id)) return new Result(false, "general.unknown_land");
                int updated;
                try (PreparedStatement upd = connection.prepareStatement(
                        "UPDATE land_spawns SET world_name=?,x=?,y=?,z=?,yaw=?,pitch=? WHERE land_id=?")) {
                    upd.setString(1, spawn.worldName());
                    upd.setDouble(2, spawn.x());
                    upd.setDouble(3, spawn.y());
                    upd.setDouble(4, spawn.z());
                    upd.setFloat(5, spawn.yaw());
                    upd.setFloat(6, spawn.pitch());
                    upd.setString(7, id);
                    updated = upd.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement ins = connection.prepareStatement(
                            "INSERT INTO land_spawns(land_id,world_name,x,y,z,yaw,pitch) VALUES(?,?,?,?,?,?,?)")) {
                        ins.setString(1, id);
                        ins.setString(2, spawn.worldName());
                        ins.setDouble(3, spawn.x());
                        ins.setDouble(4, spawn.y());
                        ins.setDouble(5, spawn.z());
                        ins.setFloat(6, spawn.yaw());
                        ins.setFloat(7, spawn.pitch());
                        ins.executeUpdate();
                    }
                }
                cacheRefreshHook.accept(id);
                return new Result(true, "admin.spawn_set");
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        });
    }

    public CompletableFuture<Result> setPrice(String landId, double price, boolean salePrice) {
        int scale = configManager == null ? 2 : configManager.currencyScale();
        final Money money;
        try {
            if (!Double.isFinite(price) || price < 0) throw new IllegalArgumentException("Invalid price");
            money = Money.of(BigDecimal.valueOf(price), scale);
        } catch (IllegalArgumentException exception) {
            return CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
        }
        String legacyColumn = salePrice ? "sale_price" : "rental_price";
        String minorColumn = salePrice ? "sale_price_minor" : "rental_price_minor";
        String successKey = salePrice ? "admin.sale_price_set" : "admin.rent_price_set";
        String id = LandIdValidator.normalize(landId);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE lands SET " + legacyColumn + "=?, updated_at=? WHERE LOWER(id)=?")) {
                        update.setBigDecimal(1, money.toBigDecimal(scale));
                        update.setLong(2, Instant.now().toEpochMilli());
                        update.setString(3, id);
                        if (update.executeUpdate() == 0) {
                            connection.rollback();
                            return new Result(false, "general.unknown_land");
                        }
                    }
                    int changed;
                    try (PreparedStatement updatePrice = connection.prepareStatement(
                            "UPDATE land_pricing SET " + minorColumn + "=? WHERE LOWER(land_id)=?")) {
                        updatePrice.setLong(1, money.minorUnits());
                        updatePrice.setString(2, id);
                        changed = updatePrice.executeUpdate();
                    }
                    if (changed == 0) {
                        try (PreparedStatement insertPrice = connection.prepareStatement("""
                                INSERT INTO land_pricing(land_id,rental_price_minor,sale_price_minor)
                                SELECT id,0,0 FROM lands WHERE LOWER(id)=?
                                """)) {
                            insertPrice.setString(1, id);
                            insertPrice.executeUpdate();
                        }
                        try (PreparedStatement updatePrice = connection.prepareStatement(
                                "UPDATE land_pricing SET " + minorColumn + "=? WHERE LOWER(land_id)=?")) {
                            updatePrice.setLong(1, money.minorUnits());
                            updatePrice.setString(2, id);
                            updatePrice.executeUpdate();
                        }
                    }
                    connection.commit();
                    cacheRefreshHook.accept(id);
                    return new Result(true, successKey);
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Set land price failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> setDuration(String landId, int days) {
        return updateNumber(landId.toLowerCase(Locale.ROOT), "rental_duration_days", days, "admin.duration_set");
    }

    public CompletableFuture<Result> setDeposit(String landId, double deposit) {
        return updateNumber(landId.toLowerCase(Locale.ROOT), "rental_deposit", deposit, "admin.deposit_set");
    }

    public CompletableFuture<Result> setType(String landId, String type) {
        String id = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE lands SET type=?, updated_at=? WHERE LOWER(id)=?")) {
                statement.setString(1, type.toLowerCase(Locale.ROOT));
                statement.setLong(2, Instant.now().toEpochMilli());
                statement.setString(3, id);
                if (statement.executeUpdate() == 0) return new Result(false, "general.unknown_land");
                cacheRefreshHook.accept(id);
                regionSyncPort.syncLand(id);
                return new Result(true, "admin.type_set");
            } catch (SQLException exception) {
                plugin.getLogger().warning("Set land type failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> setEnabled(String landId, boolean enabled) {
        return transitionSpecialStatus(landId, LandStatus.DISABLED, !enabled,
                enabled ? "admin.land_enabled" : "admin.land_disabled",
                configManager != null && configManager.pauseTimerOnDisable());
    }

    public CompletableFuture<Result> setMaintenance(String landId, boolean maintenance) {
        return transitionSpecialStatus(landId, LandStatus.MAINTENANCE, maintenance,
                maintenance ? "admin.maintenance_on" : "admin.maintenance_off",
                configManager == null || configManager.pauseTimerOnMaintenance());
    }

    private CompletableFuture<Result> transitionSpecialStatus(
            String landId, LandStatus specialStatus, boolean entering, String successKey, boolean pauseTimer) {
        String id = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    LandStatus current;
                    LockPhase phase;
                    String prevRaw;
                    long pausedAt;
                    try (PreparedStatement sel = connection.prepareStatement(
                            "SELECT status, lock_phase, previous_status, paused_at FROM lands WHERE LOWER(id)=?")) {
                        sel.setString(1, id);
                        try (ResultSet rs = sel.executeQuery()) {
                            if (!rs.next()) {
                                connection.rollback();
                                return new Result(false, "general.unknown_land");
                            }
                            current = LandStatus.valueOf(rs.getString("status"));
                            String lp = rs.getString("lock_phase");
                            phase = lp == null || lp.isBlank() ? LockPhase.NONE : LockPhase.valueOf(lp);
                            prevRaw = rs.getString("previous_status");
                            pausedAt = rs.getLong("paused_at");
                            if (rs.wasNull()) pausedAt = 0L;
                        }
                    }

                    long now = Instant.now().toEpochMilli();
                    if (entering) {
                        if (current == specialStatus) {
                            connection.rollback();
                            return new Result(true, successKey);
                        }
                        LandStateMachine.requireTransition(current, phase, specialStatus, LockPhase.NONE);
                        try (PreparedStatement upd = connection.prepareStatement(
                                "UPDATE lands SET status=?, lock_phase='NONE', previous_status=?, paused_at=?, enabled=?, updated_at=? WHERE LOWER(id)=?")) {
                            upd.setString(1, specialStatus.name());
                            upd.setString(2, current.name());
                            if (pauseTimer) upd.setLong(3, now);
                            else upd.setNull(3, java.sql.Types.BIGINT);
                            upd.setBoolean(4, specialStatus != LandStatus.DISABLED);
                            upd.setLong(5, now);
                            upd.setString(6, id);
                            upd.executeUpdate();
                        }
                    } else {
                        if (current != specialStatus) {
                            connection.rollback();
                            return new Result(false, "admin.land_active");
                        }
                        LandStatus restored = prevRaw == null || prevRaw.isBlank()
                                ? LandStatus.AVAILABLE : LandStatus.valueOf(prevRaw);
                        LandStateMachine.requireTransition(current, phase, restored, LockPhase.NONE);
                        if (pausedAt > 0 && restored == LandStatus.RENTED) {
                            long delta = Math.max(0L, now - pausedAt);
                            try (PreparedStatement comp = connection.prepareStatement(
                                    "UPDATE rentals SET expires_at = expires_at + ? WHERE land_id=? AND status='ACTIVE'")) {
                                comp.setLong(1, delta);
                                comp.setString(2, id);
                                comp.executeUpdate();
                            }
                        }
                        try (PreparedStatement upd = connection.prepareStatement(
                                "UPDATE lands SET status=?, previous_status=NULL, paused_at=NULL, enabled=TRUE, updated_at=? WHERE LOWER(id)=?")) {
                            upd.setString(1, restored.name());
                            upd.setLong(2, now);
                            upd.setString(3, id);
                            upd.executeUpdate();
                        }
                    }
                    connection.commit();
                    cacheRefreshHook.accept(id);
                    regionSyncPort.syncLand(id);
                    return new Result(true, successKey);
                } catch (IllegalStateTransitionException e) {
                    connection.rollback();
                    return new Result(false, "admin.land_active");
                } catch (SQLException e) {
                    connection.rollback();
                    throw e;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Status change failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> forceExpire(String landId) {
        String id = landId.toLowerCase(Locale.ROOT);
        int graceDays = configManager == null ? 7 : configManager.graceDays();
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (!landExists(connection, id)) {
                        connection.rollback();
                        return new Result(false, "general.unknown_land");
                    }
                    long now = Instant.now().toEpochMilli();
                    long graceEnds = now + graceDays * 86400_000L;
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE rentals SET status='EXPIRED', grace_ends_at=?
                            WHERE land_id=? AND status='ACTIVE'
                            """)) {
                        update.setLong(1, graceEnds);
                        update.setString(2, id);
                        if (update.executeUpdate() != 1) {
                            connection.rollback();
                            return new Result(false, "admin.no_active_rental");
                        }
                    }
                    deleteByLandId(connection, "land_active_contracts", id);
                    deleteByLandId(connection, "land_members", id);
                    LockPhase targetPhase = graceDays > 0 ? LockPhase.GRACE : LockPhase.LOCKED;
                    try (PreparedStatement updateLand = connection.prepareStatement(
                            "UPDATE lands SET status='EXPIRED_LOCKED', lock_phase=?, updated_at=? WHERE LOWER(id)=?")) {
                        updateLand.setString(1, targetPhase.name());
                        updateLand.setLong(2, now);
                        updateLand.setString(3, id);
                        updateLand.executeUpdate();
                    }
                    recordHistory(connection, id, null, "FORCE_EXPIRE", "phase=" + targetPhase);
                    connection.commit();
                    cacheRefreshHook.accept(id);
                    regionSyncPort.syncLand(id);
                    return new Result(true, "admin.rental_expired");
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Force expire land failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> unlock(String landId) {
        String id = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE lands SET status='AVAILABLE', lock_phase='NONE', updated_at=? WHERE LOWER(id)=? AND status='EXPIRED_LOCKED'")) {
                statement.setLong(1, Instant.now().toEpochMilli());
                statement.setString(2, id);
                if (statement.executeUpdate() == 1) {
                    cacheRefreshHook.accept(id);
                    regionSyncPort.syncLand(id);
                    return new Result(true, "admin.land_unlocked");
                }
                if (!landExists(connection, id)) return new Result(false, "general.unknown_land");
                return new Result(false, "admin.land_not_locked");
            } catch (SQLException exception) {
                plugin.getLogger().warning("Unlock land failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> reset(String landId) {
        String id = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (!landExists(connection, id)) {
                        return new Result(false, "general.unknown_land");
                    }
                    if (hasActiveContract(connection, id)) {
                        connection.rollback();
                        return new Result(false, "admin.land_active");
                    }
                    try (PreparedStatement updateLand = connection.prepareStatement(
                            "UPDATE lands SET status='AVAILABLE', lock_phase='NONE', previous_status=NULL, updated_at=? WHERE LOWER(id)=?")) {
                        updateLand.setLong(1, Instant.now().toEpochMilli());
                        updateLand.setString(2, id);
                        updateLand.executeUpdate();
                    }
                    deleteByLandId(connection, "land_active_contracts", id);
                    deleteByLandId(connection, "land_members", id);
                    recordHistory(connection, id, null, "RESET", "");
                    connection.commit();
                    cacheRefreshHook.accept(id);
                    regionSyncPort.syncLand(id);
                    return new Result(true, "admin.land_reset");
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Reset land failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    private CompletableFuture<Result> updateNumber(String landId, String column, double value, String successKey) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE lands SET " + column + "=?, updated_at=? WHERE LOWER(id)=?")) {
                statement.setDouble(1, value);
                statement.setLong(2, Instant.now().toEpochMilli());
                statement.setString(3, landId);
                if (statement.executeUpdate() == 0) return new Result(false, "general.unknown_land");
                cacheRefreshHook.accept(landId);
                return new Result(true, successKey);
            } catch (SQLException exception) {
                plugin.getLogger().warning("Update land setting failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    private boolean landExists(Connection connection, String landId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM lands WHERE LOWER(id)=?")) {
            statement.setString(1, landId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean hasActiveContract(Connection connection, String landId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM land_active_contracts WHERE land_id=?
                UNION ALL
                SELECT 1 FROM rentals WHERE land_id=? AND status='ACTIVE'
                UNION ALL
                SELECT 1 FROM ownerships WHERE land_id=? AND status='ACTIVE'
                """)) {
            statement.setString(1, landId);
            statement.setString(2, landId);
            statement.setString(3, landId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void deleteByLandId(Connection connection, String table, String landId) throws SQLException {
        if (!java.util.Set.of("land_members", "land_active_contracts", "land_geometry",
                "land_geometry_points", "land_spawns", "land_pricing", "rentals",
                "ownerships", "land_transfers", "land_block_rules", "land_block_counters",
                "sale_signs").contains(table)) {
            throw new IllegalArgumentException("Unsupported table: " + table);
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM " + table + " WHERE LOWER(land_id)=?")) {
            statement.setString(1, landId);
            statement.executeUpdate();
        }
    }

    private CompletableFuture<Boolean> checkPreCreate(UUID actorId, String landId, String worldName) {
        if (plugin == null || plugin.getServer() == null) return CompletableFuture.completedFuture(true);
        return Sync.main(plugin, () -> {
            Player actor = actorId == null ? null : Bukkit.getPlayer(actorId);
            PreLandCreateEvent event = new PreLandCreateEvent(actor, landId, worldName);
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled();
        });
    }

    private void firePostCreate(String landId, String worldName) {
        if (plugin == null || plugin.getServer() == null) return;
        Sync.main(plugin, () -> Bukkit.getPluginManager().callEvent(new LandCreateEvent(landId, worldName)));
    }

    private CompletableFuture<Boolean> checkPreDelete(String landId) {
        if (plugin == null || plugin.getServer() == null) return CompletableFuture.completedFuture(true);
        return Sync.main(plugin, () -> {
            PreLandDeleteEvent event = new PreLandDeleteEvent(landId);
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled();
        });
    }

    private void firePostDelete(String landId) {
        if (plugin == null || plugin.getServer() == null) return;
        Sync.main(plugin, () -> Bukkit.getPluginManager().callEvent(new LandDeleteEvent(landId)));
    }

    private void recordHistory(Connection connection, String landId, UUID actor, String action, String details)
            throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO land_history(land_id, player_uuid, action, details, created_at) VALUES(?,?,?,?,?)")) {
            stmt.setString(1, landId);
            stmt.setString(2, actor == null ? null : actor.toString());
            stmt.setString(3, action);
            stmt.setString(4, details);
            stmt.setLong(5, Instant.now().toEpochMilli());
            stmt.executeUpdate();
        }
    }
}
