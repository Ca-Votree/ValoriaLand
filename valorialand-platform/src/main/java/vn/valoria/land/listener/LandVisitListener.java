package vn.valoria.land.listener;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.util.Sync;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Handles enter/exit land notices via SpatialIndex, name_cache updates, and offline expiration reminders.
 */
public final class LandVisitListener implements Listener {
    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final ConfigManager config;
    private final MessageService messages;
    private final ValoriaLandApiImpl api;
    private final Map<UUID, String> playerLands = new ConcurrentHashMap<>();

    public LandVisitListener(JavaPlugin plugin, DatabaseManager database,
                             ConfigManager config, MessageService messages, ValoriaLandApiImpl api) {
        this.plugin = plugin;
        this.database = database;
        this.config = config;
        this.messages = messages;
        this.api = api;
    }

    public void start() {
        api.warmUpCaches();
    }

    public void stop() {
        playerLands.clear();
    }

    public void refresh() {
        api.warmUpCaches();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        api.nameCacheRepository().upsert(player.getUniqueId(), player.getName());

        // Deliver pending expiration reminders to player on join
        database.runAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement("""
                         SELECT r.id AS rental_id, r.land_id, r.expires_at
                         FROM rentals r
                         WHERE r.tenant_uuid=? AND r.status='ACTIVE'
                         """)) {
                stmt.setString(1, player.getUniqueId().toString());
                long now = Instant.now().toEpochMilli();
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        String rentalId = rs.getString("rental_id");
                        String landId = rs.getString("land_id");
                        long expiresAt = rs.getLong("expires_at");
                        long hoursLeft = Math.max(0, (expiresAt - now) / 3600_000L);
                        for (int threshold : config.reminderThresholdsHours()) {
                            if (hoursLeft <= threshold) {
                                String key = "h_" + threshold;
                                if (!hasReminder(connection, rentalId, key)) {
                                    markReminderSent(connection, rentalId, key);
                                    Sync.main(plugin, () -> {
                                        if (player.isOnline()) {
                                            messages.send(player, "rental.reminder", Map.of(
                                                    "land_id", landId,
                                                    "remaining", hoursLeft + "h"));
                                        }
                                    });
                                    break;
                                }
                            }
                        }
                    }
                }
            } catch (SQLException ignored) {}
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null || sameBlock(from, to)) return;
        World world = to.getWorld();
        if (world == null) return;
        Player player = event.getPlayer();
        String previous = playerLands.get(player.getUniqueId());
        Optional<String> currentOpt = api.spatialIndex().findAt(
                world.getName(), to.getBlockX(), to.getBlockY(), to.getBlockZ());
        String current = currentOpt.orElse(null);
        if (previous != null && previous.equals(current)) return;

        if (current == null) playerLands.remove(player.getUniqueId());
        else playerLands.put(player.getUniqueId(), current);

        if (!config.landNoticesEnabled()) return;
        if (previous != null) notifyMove(player, previous, "land.exited", "land.owner_exited");
        if (current != null) notifyMove(player, current, "land.entered", "land.owner_entered");
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        playerLands.remove(event.getPlayer().getUniqueId());
    }

    private void notifyMove(Player visitor, String landId, String visitorKey, String ownerKey) {
        Optional<Land> landOpt = api.getCachedLand(landId);
        if (landOpt.isEmpty()) return;
        Land land = landOpt.get();
        Optional<UUID> holderOpt = api.getCachedHolder(landId);
        if (holderOpt.isEmpty()) return;
        UUID holderId = holderOpt.get();
        String ownerName = playerName(holderId);
        messages.send(visitor, visitorKey,
                Map.of("land", land.name(), "owner", ownerName, "player", visitor.getName()));
        if (config.notifyLandOwner() && !holderId.equals(visitor.getUniqueId())) {
            Player owner = Bukkit.getPlayer(holderId);
            if (owner != null) {
                messages.send(owner, ownerKey,
                        Map.of("land", land.name(), "owner", ownerName, "player", visitor.getName()));
            }
        }
    }

    private boolean hasReminder(Connection connection, String rentalId, String key) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT 1 FROM land_reminders WHERE rental_id=? AND reminder_key=?")) {
            stmt.setString(1, rentalId);
            stmt.setString(2, key);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void markReminderSent(Connection connection, String rentalId, String key) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO land_reminders(id, rental_id, reminder_key, sent_at) VALUES(?,?,?,?)")) {
            stmt.setString(1, UUID.randomUUID().toString());
            stmt.setString(2, rentalId);
            stmt.setString(3, key);
            stmt.setLong(4, Instant.now().toEpochMilli());
            stmt.executeUpdate();
        }
    }

    private String playerName(UUID playerId) {
        Player online = Bukkit.getPlayer(playerId);
        if (online != null) return online.getName();
        String offlineName = Bukkit.getOfflinePlayer(playerId).getName();
        return offlineName == null ? playerId.toString() : offlineName;
    }

    private boolean sameBlock(Location first, Location second) {
        return first.getWorld() == second.getWorld()
                && first.getBlockX() == second.getBlockX()
                && first.getBlockY() == second.getBlockY()
                && first.getBlockZ() == second.getBlockZ();
    }
}
