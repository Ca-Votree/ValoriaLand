package vn.valoria.land.scheduler;

import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import vn.valoria.land.database.BackupManager;
import vn.valoria.land.database.DatabaseManager;

import java.sql.Connection;
import java.time.Duration;

public final class AuditRetentionScheduler {
    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final int retentionDays;
    private BukkitTask task;

    public AuditRetentionScheduler(JavaPlugin plugin, DatabaseManager database, int retentionDays) {
        this.plugin = plugin;
        this.database = database;
        this.retentionDays = retentionDays;
    }

    public void start() {
        if (retentionDays == 0) return;
        if (retentionDays < 0) {
            plugin.getLogger().severe("audit.retention-days must not be negative; retention cleanup is disabled.");
            return;
        }
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::purge,
                20L * 60, 20L * 60 * 60 * 24);
    }

    public void stop() {
        if (task != null) task.cancel();
    }

    private void purge() {
        if (!plugin.isEnabled()) return;
        long cutoff = System.currentTimeMillis() - Duration.ofDays(retentionDays).toMillis();
        database.runAsync(() -> {
            try (Connection connection = database.getConnection()) {
                int removed = BackupManager.purgeAudit(connection, cutoff);
                if (removed > 0 && plugin.isEnabled()) {
                    plugin.getLogger().info("Purged " + removed + " audit/history rows beyond retention.");
                }
            } catch (Exception exception) {
                if (plugin.isEnabled()) {
                    plugin.getLogger().warning("Audit retention cleanup failed: " + exception.getMessage());
                }
            }
        }).exceptionally(exception -> {
            if (plugin.isEnabled()) {
                plugin.getLogger().warning("Could not schedule audit retention cleanup: "
                        + exception.getMessage());
            }
            return null;
        });
    }
}
