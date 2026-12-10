package vn.valoria.land.service;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.AsyncDatabase;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Checks player land ownership/rental limits from settings/limits.yml (spec section 6.5).
 */
public final class LimitService {
    public record LimitCheck(boolean allowed, String messageKey, String limitValue) {
        public static LimitCheck ok() { return new LimitCheck(true, null, ""); }
        public static LimitCheck denied(String key, long limit) {
            return new LimitCheck(false, key, Long.toString(limit));
        }
    }

    public record PlayerGroupLimit(int maxRented, int maxOwned, long maxTotalArea) {}

    private final ConfigManager configManager;
    private final AsyncDatabase database;

    public LimitService(ConfigManager configManager, AsyncDatabase database) {
        this.configManager = configManager;
        this.database = database;
    }

    public PlayerGroupLimit resolveGroupLimit(Set<String> groupNames) {
        YamlConfiguration cfg = configManager.settings("limits");
        ConfigurationSection groups = cfg.getConfigurationSection("limits.groups");
        if (groups == null) {
            return new PlayerGroupLimit(2, 1, 5000);
        }
        int maxRented = groups.getInt("default.max-rented", 2);
        int maxOwned = groups.getInt("default.max-owned", 1);
        long maxArea = groups.getLong("default.max-total-area", 5000);

        if (groupNames != null) {
            for (String group : groupNames) {
                if (groups.contains(group)) {
                    maxRented = Math.max(maxRented, groups.getInt(group + ".max-rented", maxRented));
                    maxOwned = Math.max(maxOwned, groups.getInt(group + ".max-owned", maxOwned));
                    maxArea = Math.max(maxArea, groups.getLong(group + ".max-total-area", maxArea));
                }
            }
        }
        return new PlayerGroupLimit(maxRented, maxOwned, maxArea);
    }

    public CompletableFuture<LimitCheck> checkAcquire(
            UUID playerId,
            boolean isRental,
            String landType,
            String worldName,
            long candidateArea,
            Set<String> limitGroups,
            boolean bypass) {
        if (bypass) return CompletableFuture.completedFuture(LimitCheck.ok());
        PlayerGroupLimit groupLimit = resolveGroupLimit(limitGroups);
        YamlConfiguration cfg = configManager.settings("limits");
        int perTypeLimit = cfg.getInt("limits.per-type." + landType + ".max-per-player", Integer.MAX_VALUE);
        int perWorldLimit = cfg.getInt("limits.per-world." + worldName + ".max-per-player", Integer.MAX_VALUE);

        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                int rentedCount = count(connection,
                        "SELECT COUNT(*) FROM rentals WHERE tenant_uuid=? AND status='ACTIVE'",
                        playerId.toString());
                if (isRental && rentedCount >= groupLimit.maxRented()) {
                    return LimitCheck.denied("limits.max_rented", groupLimit.maxRented());
                }
                int ownedCount = count(connection,
                        "SELECT COUNT(*) FROM ownerships WHERE owner_uuid=? AND status='ACTIVE'",
                        playerId.toString());
                if (!isRental && ownedCount >= groupLimit.maxOwned()) {
                    return LimitCheck.denied("limits.max_owned", groupLimit.maxOwned());
                }
                long currentArea = sumArea(connection, playerId);
                if (currentArea + candidateArea > groupLimit.maxTotalArea()) {
                    return LimitCheck.denied("limits.max_area", groupLimit.maxTotalArea());
                }
                if (perTypeLimit < Integer.MAX_VALUE) {
                    int typeCount = countByType(connection, playerId, landType);
                    if (typeCount >= perTypeLimit) {
                        return LimitCheck.denied("limits.max_per_type", perTypeLimit);
                    }
                }
                if (perWorldLimit < Integer.MAX_VALUE) {
                    int worldCount = countByWorld(connection, playerId, worldName);
                    if (worldCount >= perWorldLimit) {
                        return LimitCheck.denied("limits.max_per_world", perWorldLimit);
                    }
                }
                return LimitCheck.ok();
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    private int count(Connection connection, String sql, String param) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, param);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private long sumArea(Connection connection, UUID playerId) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("""
                SELECT COALESCE(SUM(l.area), 0)
                FROM lands l
                WHERE l.id IN (
                    SELECT land_id FROM rentals WHERE tenant_uuid=? AND status='ACTIVE'
                    UNION
                    SELECT land_id FROM ownerships WHERE owner_uuid=? AND status='ACTIVE'
                )
                """)) {
            stmt.setString(1, playerId.toString());
            stmt.setString(2, playerId.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private int countByType(Connection connection, UUID playerId, String landType) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("""
                SELECT COUNT(*) FROM lands l
                WHERE l.type=? AND l.id IN (
                    SELECT land_id FROM rentals WHERE tenant_uuid=? AND status='ACTIVE'
                    UNION
                    SELECT land_id FROM ownerships WHERE owner_uuid=? AND status='ACTIVE'
                )
                """)) {
            stmt.setString(1, landType);
            stmt.setString(2, playerId.toString());
            stmt.setString(3, playerId.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private int countByWorld(Connection connection, UUID playerId, String worldName) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("""
                SELECT COUNT(*) FROM lands l
                WHERE l.world_name=? AND l.id IN (
                    SELECT land_id FROM rentals WHERE tenant_uuid=? AND status='ACTIVE'
                    UNION
                    SELECT land_id FROM ownerships WHERE owner_uuid=? AND status='ACTIVE'
                )
                """)) {
            stmt.setString(1, worldName);
            stmt.setString(2, playerId.toString());
            stmt.setString(3, playerId.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }
}
