package vn.valoria.land.scheduler;

import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import vn.valoria.land.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;

public final class ContractExpirationScheduler {
    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private BukkitTask task;

    public ContractExpirationScheduler(JavaPlugin plugin, DatabaseManager database) {
        this.plugin = plugin;
        this.database = database;
    }

    public void start() {
        task = plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> {
                    if (plugin.isEnabled()) database.runAsync(this::expireContracts);
                },
                20L * 60, 20L * 60);
    }

    public void stop() {
        if (task != null) task.cancel();
    }

    private void expireContracts() {
        if (!plugin.isEnabled()) return;
        long now = Instant.now().toEpochMilli();
        try (Connection connection = database.getConnection();
             PreparedStatement expired = connection.prepareStatement(
                     "SELECT land_id FROM rentals WHERE status='ACTIVE' AND expires_at <= ?");
             PreparedStatement updateRental = connection.prepareStatement(
                     "UPDATE rentals SET status='EXPIRED' WHERE land_id=? AND status='ACTIVE'");
             PreparedStatement updateLand = connection.prepareStatement(
                     "UPDATE lands SET status='EXPIRED_LOCKED' WHERE id=?");
             PreparedStatement removeActive = connection.prepareStatement(
                     "DELETE FROM land_active_contracts WHERE land_id=?")) {
            expired.setLong(1, now);
            try (ResultSet rs = expired.executeQuery()) {
                while (rs.next()) {
                    String landId = rs.getString("land_id");
                    updateRental.setString(1, landId);
                    updateRental.executeUpdate();
                    updateLand.setString(1, landId);
                    updateLand.executeUpdate();
                    removeActive.setString(1, landId);
                    removeActive.executeUpdate();
                }
            }
        } catch (Exception exception) {
            if (plugin.isEnabled()) {
                plugin.getLogger().warning("Contract expiration failed: " + exception.getMessage());
            }
        }
    }
}
