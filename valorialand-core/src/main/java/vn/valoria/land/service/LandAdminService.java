package vn.valoria.land.service;

import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.Money;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.geometry.RectangleGeometry;
import vn.valoria.land.api.model.LandIdValidator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public final class LandAdminService {
    public record Result(boolean success, String messageKey) {}

    private final JavaPlugin plugin;
    private final DatabaseManager database;

    public LandAdminService(JavaPlugin plugin, DatabaseManager database) {
        this.plugin = plugin;
        this.database = database;
    }

    public CompletableFuture<Result> create(String landId, UUID worldId, RectangleGeometry geometry) {
        String id;
        try {
            id = LandIdValidator.normalize(landId);
        } catch (IllegalArgumentException exception) {
            return CompletableFuture.completedFuture(new Result(false, "admin.invalid_id"));
        }
        return database.supplyAsync(() -> {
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
                            SELECT min_x,max_x,min_y,max_y,min_z,max_z FROM land_geometry
                            WHERE world_name=? AND geometry_type='RECTANGLE'
                            """)) {
                        statement.setString(1, geometry.worldName());
                        try (ResultSet rs = statement.executeQuery()) {
                            while (rs.next()) {
                                RectangleGeometry existing = new RectangleGeometry(
                                        geometry.worldName(),
                                        rs.getInt("min_x"), rs.getInt("max_x"),
                                        rs.getInt("min_y"), rs.getInt("max_y"),
                                        rs.getInt("min_z"), rs.getInt("max_z"));
                                if (geometry.overlaps(existing)) {
                                    connection.rollback();
                                    return new Result(false, "admin.geometry_overlap");
                                }
                            }
                        }
                    }
                    try (PreparedStatement land = connection.prepareStatement("""
                            INSERT INTO lands(id,name,type,status,world_id,world_name,area,
                                rental_price,sale_price,rental_duration_days,rental_deposit)
                            VALUES(?,?,?,'AVAILABLE',?,?,?,0,0,30,0)
                            """);
                         PreparedStatement bounds = connection.prepareStatement("""
                            INSERT INTO land_geometry(land_id,geometry_type,world_name,
                                min_x,max_x,min_y,max_y,min_z,max_z)
                            VALUES(?,'RECTANGLE',?,?,?,?,?,?,?)
                            """)) {
                        land.setString(1, id);
                        land.setString(2, id);
                        land.setString(3, "residential");
                        land.setString(4, worldId.toString());
                        land.setString(5, geometry.worldName());
                        land.setLong(6, geometry.calculateArea());
                        land.executeUpdate();

                        bounds.setString(1, id);
                        bounds.setString(2, geometry.worldName());
                        bounds.setInt(3, geometry.minX());
                        bounds.setInt(4, geometry.maxX());
                        bounds.setInt(5, geometry.minY());
                        bounds.setInt(6, geometry.maxY());
                        bounds.setInt(7, geometry.minZ());
                        bounds.setInt(8, geometry.maxZ());
                        bounds.executeUpdate();
                    }
                    try (PreparedStatement price = connection.prepareStatement("""
                            INSERT INTO land_pricing(land_id,rental_price_minor,sale_price_minor)
                            VALUES(?,NULL,NULL)
                            """)) {
                        price.setString(1, id);
                        price.executeUpdate();
                    }
                    connection.commit();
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
        });
    }

    private boolean isUniqueConstraintViolation(SQLException exception) {
        String state = exception.getSQLState();
        return exception.getErrorCode() == 19
                || exception.getErrorCode() == 1062
                || "23505".equals(state)
                || "23000".equals(state);
    }

    public CompletableFuture<Result> delete(String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (!landExists(connection, landId)) {
                        return new Result(false, "general.unknown_land");
                    }
                    if (hasActiveContract(connection, landId)) {
                        return new Result(false, "admin.land_active");
                    }
                    deleteByLandId(connection, "land_members", landId);
                    deleteByLandId(connection, "land_active_contracts", landId);
                    deleteByLandId(connection, "land_geometry", landId);
                    deleteByLandId(connection, "rentals", landId);
                    deleteByLandId(connection, "ownerships", landId);
                    deleteByLandId(connection, "land_transfers", landId);
                    try (PreparedStatement deleteLand = connection.prepareStatement(
                            "DELETE FROM lands WHERE id=?")) {
                        deleteLand.setString(1, landId);
                        deleteLand.executeUpdate();
                    }
                    connection.commit();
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

    public CompletableFuture<Result> setPrice(String landId, double price, boolean salePrice) {
        final Money money;
        try {
            if (!Double.isFinite(price) || price < 0) throw new IllegalArgumentException("Invalid price");
            money = Money.of(java.math.BigDecimal.valueOf(price), 2);
        } catch (IllegalArgumentException exception) {
            return CompletableFuture.completedFuture(new Result(false, "admin.invalid_value"));
        }
        String legacyColumn = salePrice ? "sale_price" : "rental_price";
        String minorColumn = salePrice ? "sale_price_minor" : "rental_price_minor";
        String successKey = salePrice ? "admin.sale_price_set" : "admin.rent_price_set";
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE lands SET " + legacyColumn + "=? WHERE LOWER(id)=?")) {
                        update.setBigDecimal(1, money.toBigDecimal(2));
                        update.setString(2, LandIdValidator.normalize(landId));
                        if (update.executeUpdate() == 0) {
                            connection.rollback();
                            return new Result(false, "general.unknown_land");
                        }
                    }
                    int changed;
                    try (PreparedStatement updatePrice = connection.prepareStatement(
                            "UPDATE land_pricing SET " + minorColumn + "=? WHERE LOWER(land_id)=?")) {
                        updatePrice.setLong(1, money.minorUnits());
                        updatePrice.setString(2, LandIdValidator.normalize(landId));
                        changed = updatePrice.executeUpdate();
                    }
                    if (changed == 0) {
                        try (PreparedStatement insertPrice = connection.prepareStatement("""
                                INSERT INTO land_pricing(land_id,rental_price_minor,sale_price_minor)
                                SELECT id,0,0 FROM lands WHERE LOWER(id)=?
                                """)) {
                            insertPrice.setString(1, LandIdValidator.normalize(landId));
                            insertPrice.executeUpdate();
                        }
                        try (PreparedStatement updatePrice = connection.prepareStatement(
                                "UPDATE land_pricing SET " + minorColumn + "=? WHERE LOWER(land_id)=?")) {
                            updatePrice.setLong(1, money.minorUnits());
                            updatePrice.setString(2, LandIdValidator.normalize(landId));
                            updatePrice.executeUpdate();
                        }
                    }
                    connection.commit();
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
        return updateNumber(landId, "rental_duration_days", days, "admin.duration_set");
    }

    public CompletableFuture<Result> setDeposit(String landId, double deposit) {
        return updateNumber(landId, "rental_deposit", deposit, "admin.deposit_set");
    }

    public CompletableFuture<Result> setType(String landId, String type) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("UPDATE lands SET type=? WHERE id=?")) {
                statement.setString(1, type);
                statement.setString(2, landId);
                if (statement.executeUpdate() == 0) return new Result(false, "general.unknown_land");
                return new Result(true, "admin.type_set");
            } catch (SQLException exception) {
                plugin.getLogger().warning("Set land type failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> setEnabled(String landId, boolean enabled) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(enabled
                         ? "UPDATE lands SET status='AVAILABLE' WHERE id=? AND status='DISABLED'"
                         : "UPDATE lands SET status='DISABLED' WHERE id=? AND status='AVAILABLE'")) {
                statement.setString(1, landId);
                if (statement.executeUpdate() == 1) {
                    return new Result(true, enabled ? "admin.land_enabled" : "admin.land_disabled");
                }
                if (!landExists(connection, landId)) return new Result(false, "general.unknown_land");
                return new Result(false, "admin.land_active");
            } catch (SQLException exception) {
                plugin.getLogger().warning("Change land availability failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> forceExpire(String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (!landExists(connection, landId)) {
                        connection.rollback();
                        return new Result(false, "general.unknown_land");
                    }
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE rentals SET status='EXPIRED'
                            WHERE land_id=? AND status='ACTIVE'
                            """)) {
                        update.setString(1, landId);
                        if (update.executeUpdate() != 1) {
                            connection.rollback();
                            return new Result(false, "admin.no_active_rental");
                        }
                    }
                    deleteByLandId(connection, "land_active_contracts", landId);
                    try (PreparedStatement updateLand = connection.prepareStatement(
                            "UPDATE lands SET status='EXPIRED_LOCKED' WHERE id=?")) {
                        updateLand.setString(1, landId);
                        updateLand.executeUpdate();
                    }
                    connection.commit();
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
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE lands SET status='AVAILABLE' WHERE id=? AND status='EXPIRED_LOCKED'")) {
                statement.setString(1, landId);
                if (statement.executeUpdate() == 1) return new Result(true, "admin.land_unlocked");
                if (!landExists(connection, landId)) return new Result(false, "general.unknown_land");
                return new Result(false, "admin.land_not_locked");
            } catch (SQLException exception) {
                plugin.getLogger().warning("Unlock land failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<Result> reset(String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (!landExists(connection, landId)) {
                        return new Result(false, "general.unknown_land");
                    }
                    if (hasActiveContract(connection, landId)) {
                        connection.rollback();
                        return new Result(false, "admin.land_active");
                    }
                    try (PreparedStatement updateLand = connection.prepareStatement(
                            "UPDATE lands SET status='AVAILABLE' WHERE id=?")) {
                        updateLand.setString(1, landId);
                        updateLand.executeUpdate();
                    }
                    deleteByLandId(connection, "land_active_contracts", landId);
                    deleteByLandId(connection, "land_members", landId);
                    connection.commit();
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
                         "UPDATE lands SET " + column + "=? WHERE id=?")) {
                statement.setDouble(1, value);
                statement.setString(2, landId);
                if (statement.executeUpdate() == 0) return new Result(false, "general.unknown_land");
                return new Result(true, successKey);
            } catch (SQLException exception) {
                plugin.getLogger().warning("Update land setting failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    private boolean landExists(Connection connection, String landId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM lands WHERE id=?")) {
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
                "rentals", "ownerships", "land_transfers").contains(table)) {
            throw new IllegalArgumentException("Unsupported table: " + table);
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM " + table + " WHERE land_id=?")) {
            statement.setString(1, landId);
            statement.executeUpdate();
        }
    }
}
