package vn.valoria.land.listener;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.geometry.RectangleGeometry;
import vn.valoria.land.localization.MessageService;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class LandVisitListener implements Listener {
    private record OwnedRegion(String id, String name, UUID owner, RectangleGeometry geometry) {}

    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final ConfigManager config;
    private final MessageService messages;
    private final Map<UUID, OwnedRegion> playerRegions = new ConcurrentHashMap<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile Map<String, List<OwnedRegion>> regionsByWorld = Map.of();
    private volatile boolean stopped;
    private BukkitTask refreshTask;

    public LandVisitListener(JavaPlugin plugin, DatabaseManager database,
                             ConfigManager config, MessageService messages) {
        this.plugin = plugin;
        this.database = database;
        this.config = config;
        this.messages = messages;
    }

    public void start() {
        stopped = false;
        refreshTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::refresh, 20L, 20L * 5);
    }

    public void stop() {
        stopped = true;
        if (refreshTask != null) refreshTask.cancel();
    }

    public void refresh() {
        if (stopped || !plugin.isEnabled() || !refreshing.compareAndSet(false, true)) return;
        database.supplyAsync(() -> {
            try {
                return loadRegions();
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        }).whenComplete((snapshot, error) -> {
            refreshing.set(false);
            if (stopped || !plugin.isEnabled()) return;
            if (error != null) {
                plugin.getLogger().warning("Could not refresh land visit regions: " + error.getMessage());
                return;
            }
            regionsByWorld = snapshot;
        });
    }

    private Map<String, List<OwnedRegion>> loadRegions() throws SQLException {
        Map<String, List<OwnedRegion>> loaded = new HashMap<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT l.id,l.name,l.status,
                            COALESCE(r.tenant_uuid,o.owner_uuid) AS owner_uuid,
                            g.world_name,g.min_x,g.max_x,g.min_y,g.max_y,g.min_z,g.max_z
                     FROM lands l
                     JOIN land_geometry g ON g.land_id=l.id
                     LEFT JOIN rentals r ON r.land_id=l.id AND r.status='ACTIVE'
                     LEFT JOIN ownerships o ON o.land_id=l.id AND o.status='ACTIVE'
                     WHERE l.status IN ('OWNED','RENTED')
                       AND (r.tenant_uuid IS NOT NULL OR o.owner_uuid IS NOT NULL)
                     """);
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                String id = rs.getString("id");
                String worldName = rs.getString("world_name");
                OwnedRegion region = new OwnedRegion(id,
                        config.landName(id, rs.getString("name")),
                        UUID.fromString(rs.getString("owner_uuid")),
                        new RectangleGeometry(worldName,
                                rs.getInt("min_x"), rs.getInt("max_x"),
                                rs.getInt("min_y"), rs.getInt("max_y"),
                                rs.getInt("min_z"), rs.getInt("max_z")));
                loaded.computeIfAbsent(worldName, ignored -> new ArrayList<>()).add(region);
            }
        } catch (SQLException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new CompletionException(exception);
        }
        Map<String, List<OwnedRegion>> snapshot = new HashMap<>();
        loaded.forEach((world, regions) -> snapshot.put(world, List.copyOf(regions)));
        return Map.copyOf(snapshot);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null || sameBlock(from, to)) return;
        Player player = event.getPlayer();
        OwnedRegion previous = playerRegions.get(player.getUniqueId());
        OwnedRegion current = findRegion(to);
        if (previous != null && current != null && previous.id().equals(current.id())) return;

        if (current == null) playerRegions.remove(player.getUniqueId());
        else playerRegions.put(player.getUniqueId(), current);

        if (!config.landNoticesEnabled()) return;
        if (previous != null) notifyExit(player, previous);
        if (current != null) notifyEnter(player, current);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        playerRegions.remove(event.getPlayer().getUniqueId());
    }

    private OwnedRegion findRegion(Location location) {
        World world = location.getWorld();
        if (world == null) return null;
        for (OwnedRegion region : regionsByWorld.getOrDefault(world.getName(), List.of())) {
            if (region.geometry().contains(location)) return region;
        }
        return null;
    }

    private void notifyEnter(Player visitor, OwnedRegion region) {
        String ownerName = playerName(region.owner());
        messages.send(visitor, "land.entered",
                Map.of("land", region.name(), "owner", ownerName, "player", visitor.getName()));
        notifyOwner(visitor, region, ownerName, "land.owner_entered");
    }

    private void notifyExit(Player visitor, OwnedRegion region) {
        String ownerName = playerName(region.owner());
        messages.send(visitor, "land.exited",
                Map.of("land", region.name(), "owner", ownerName, "player", visitor.getName()));
        notifyOwner(visitor, region, ownerName, "land.owner_exited");
    }

    private void notifyOwner(Player visitor, OwnedRegion region, String ownerName, String messageKey) {
        if (!config.notifyLandOwner() || region.owner().equals(visitor.getUniqueId())) return;
        Player owner = Bukkit.getPlayer(region.owner());
        if (owner == null) return;
        messages.send(owner, messageKey, Map.of(
                "land", region.name(), "owner", ownerName, "player", visitor.getName()));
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
