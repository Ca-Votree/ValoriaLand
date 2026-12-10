package vn.valoria.land.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import vn.valoria.land.api.event.LandExpireEvent;
import vn.valoria.land.api.model.LockPhase;
import vn.valoria.land.api.model.Money;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.util.Sync;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Periodically drives rental expiration (GRACE -> LOCKED -> optional auto-release),
 * auto-renew, reminders, transfer expiration, upkeep checks, and server_lock heartbeats.
 */
public final class ContractExpirationScheduler {
    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final ConfigManager configManager;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;
    private BukkitTask task;

    public ContractExpirationScheduler(
            JavaPlugin plugin,
            DatabaseManager database,
            ConfigManager configManager,
            ValoriaLandApiImpl api,
            MessageService messages) {
        this.plugin = plugin;
        this.database = database;
        this.configManager = configManager;
        this.api = api;
        this.messages = messages;
    }

    public void start() {
        task = plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> {
                    if (plugin.isEnabled()) {
                        database.runAsync(this::tickAsync);
                    }
                },
                20L * 30, 20L * 60);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private void tickAsync() {
        if (!plugin.isEnabled()) return;
        database.refreshServerLock();
        api.transferService().expireStale();
        processAutoRenew();
        processReminders();
        expireActiveContracts();
        escalateGraceToLocked();
        autoReleaseLockedIfEnabled();
        processOwnershipUpkeep();
    }

    private void processAutoRenew() {
        long now = Instant.now().toEpochMilli();
        long windowEnd = now + configManager.autoRenewBeforeHours() * 3600_000L;
        try (Connection connection = database.getConnection();
             PreparedStatement stmt = connection.prepareStatement("""
                     SELECT r.land_id, r.tenant_uuid
                     FROM rentals r
                     LEFT JOIN player_preferences p ON p.player_uuid=r.tenant_uuid
                     WHERE r.status='ACTIVE' AND r.expires_at > ? AND r.expires_at <= ?
                       AND (r.auto_renew=TRUE OR p.auto_renew=TRUE)
                     """)) {
            stmt.setLong(1, now);
            stmt.setLong(2, windowEnd);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    String landId = rs.getString("land_id");
                    UUID tenant = UUID.fromString(rs.getString("tenant_uuid"));
                    int days = Math.max(1, configManager.settings("rental").getInt("duration.default-days", 30));
                    api.renew(tenant, landId, days).thenAccept(res -> {
                        if (!res.success()) {
                            Sync.main(plugin, () -> {
                                Player online = Bukkit.getPlayer(tenant);
                                if (online != null) {
                                    messages.send(online, "rental.autorenew_failed", Map.of("land_id", landId));
                                }
                            });
                        }
                    });
                }
            }
        } catch (Exception ignored) {}
    }

    private void processReminders() {
        if (!configManager.settings("notifications").getBoolean("reminders.enabled", true)) return;
        long now = Instant.now().toEpochMilli();
        try (Connection connection = database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT id, land_id, tenant_uuid, expires_at FROM rentals WHERE status='ACTIVE'")) {
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    String rentalId = rs.getString("id");
                    String landId = rs.getString("land_id");
                    UUID tenant = UUID.fromString(rs.getString("tenant_uuid"));
                    long expiresAt = rs.getLong("expires_at");
                    long hoursLeft = Math.max(0, (expiresAt - now) / 3600_000L);
                    for (int threshold : configManager.reminderThresholdsHours()) {
                        if (hoursLeft <= threshold) {
                            String key = "h_" + threshold;
                            if (!hasReminder(connection, rentalId, key)) {
                                Player online = Bukkit.getPlayer(tenant);
                                if (online != null) {
                                    markReminderSent(connection, rentalId, key);
                                    Sync.main(plugin, () -> {
                                        if (online.isOnline()) {
                                            messages.send(online, "rental.reminder",
                                                    Map.of("land_id", landId, "remaining", hoursLeft + "h"));
                                        }
                                    });
                                }
                            }
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private void expireActiveContracts() {
        long now = Instant.now().toEpochMilli();
        int graceDays = configManager.graceDays();
        long graceEnds = now + graceDays * 86400_000L;
        LockPhase phase = graceDays > 0 ? LockPhase.GRACE : LockPhase.LOCKED;
        try (Connection connection = database.getConnection();
             PreparedStatement expired = connection.prepareStatement(
                     "SELECT id, land_id, tenant_uuid FROM rentals WHERE status='ACTIVE' AND expires_at <= ?");
             PreparedStatement updateRental = connection.prepareStatement(
                     "UPDATE rentals SET status='EXPIRED', grace_ends_at=?, locked_at=? WHERE id=? AND status='ACTIVE'");
             PreparedStatement updateLand = connection.prepareStatement(
                     "UPDATE lands SET status='EXPIRED_LOCKED', lock_phase=?, updated_at=? WHERE LOWER(id)=? AND status='RENTED'");
             PreparedStatement removeActive = connection.prepareStatement(
                     "DELETE FROM land_active_contracts WHERE land_id=?");
             PreparedStatement clearMembers = connection.prepareStatement(
                     "DELETE FROM land_members WHERE land_id=?")) {
            expired.setLong(1, now);
            try (ResultSet rs = expired.executeQuery()) {
                while (rs.next()) {
                    String rentalId = rs.getString("id");
                    String landId = rs.getString("land_id");
                    UUID tenant = UUID.fromString(rs.getString("tenant_uuid"));

                    updateRental.setLong(1, graceEnds);
                    if (phase == LockPhase.LOCKED) updateRental.setLong(2, now);
                    else updateRental.setNull(2, java.sql.Types.BIGINT);
                    updateRental.setString(3, rentalId);
                    updateRental.executeUpdate();

                    updateLand.setString(1, phase.name());
                    updateLand.setLong(2, now);
                    updateLand.setString(3, landId);
                    updateLand.executeUpdate();

                    removeActive.setString(1, landId);
                    removeActive.executeUpdate();

                    clearMembers.setString(1, landId);
                    clearMembers.executeUpdate();

                    api.refreshLandCache(landId);
                    api.regionSyncPort().syncLand(landId).whenComplete((synced, error) -> {
                        if (error != null || !Boolean.TRUE.equals(synced)) {
                            plugin.getLogger().warning("Could not revoke WorldGuard access for expired land "
                                    + landId + (error == null ? "" : ": " + error.getMessage()));
                        }
                    });
                    api.discordWebhookService().sendEvent("EXPIRE",
                            "Land Expired: " + landId, "Phase: " + phase.name());
                    Sync.main(plugin, () -> {
                        Bukkit.getPluginManager().callEvent(new LandExpireEvent(landId, tenant, phase));
                        Player p = Bukkit.getPlayer(tenant);
                        if (p != null) {
                            messages.send(p, phase == LockPhase.GRACE ? "rental.grace_entered" : "rental.locked",
                                    Map.of("land_id", landId, "days", Integer.toString(graceDays)));
                        }
                    });
                }
            }
        } catch (Exception exception) {
            if (plugin.isEnabled()) {
                plugin.getLogger().warning("Contract expiration failed: " + exception.getMessage());
            }
        }
    }

    private void escalateGraceToLocked() {
        long now = Instant.now().toEpochMilli();
        try (Connection connection = database.getConnection();
             PreparedStatement sel = connection.prepareStatement("""
                     SELECT l.id, r.tenant_uuid FROM lands l
                     JOIN rentals r ON r.land_id=l.id
                     WHERE l.status='EXPIRED_LOCKED' AND l.lock_phase='GRACE'
                       AND r.status='EXPIRED' AND r.grace_ends_at IS NOT NULL AND r.grace_ends_at <= ?
                     """);
             PreparedStatement updLand = connection.prepareStatement(
                     "UPDATE lands SET lock_phase='LOCKED', updated_at=? WHERE LOWER(id)=?");
             PreparedStatement updRental = connection.prepareStatement(
                     "UPDATE rentals SET locked_at=? WHERE land_id=? AND status='EXPIRED'")) {
            sel.setLong(1, now);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    String landId = rs.getString("id");
                    UUID tenant = UUID.fromString(rs.getString("tenant_uuid"));
                    updLand.setLong(1, now);
                    updLand.setString(2, landId);
                    updLand.executeUpdate();

                    updRental.setLong(1, now);
                    updRental.setString(2, landId);
                    updRental.executeUpdate();

                    api.refreshLandCache(landId);
                    Sync.main(plugin, () -> {
                        Bukkit.getPluginManager().callEvent(new LandExpireEvent(landId, tenant, LockPhase.LOCKED));
                        Player p = Bukkit.getPlayer(tenant);
                        if (p != null) {
                            messages.send(p, "rental.locked", Map.of("land_id", landId));
                        }
                    });
                }
            }
        } catch (Exception ignored) {}
    }

    private void autoReleaseLockedIfEnabled() {
        int autoReleaseDays = configManager.autoReleaseAfterDays();
        if (autoReleaseDays <= 0) return;
        long cutoff = Instant.now().toEpochMilli() - autoReleaseDays * 86400_000L;
        try (Connection connection = database.getConnection();
             PreparedStatement sel = connection.prepareStatement("""
                     SELECT l.id FROM lands l
                     JOIN rentals r ON r.land_id=l.id
                     WHERE l.status='EXPIRED_LOCKED' AND l.lock_phase='LOCKED'
                       AND r.status='EXPIRED' AND r.locked_at IS NOT NULL AND r.locked_at <= ?
                     """);
             PreparedStatement upd = connection.prepareStatement(
                     "UPDATE lands SET status='AVAILABLE', lock_phase='NONE', updated_at=? WHERE LOWER(id)=?")) {
            sel.setLong(1, cutoff);
            long now = Instant.now().toEpochMilli();
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    String landId = rs.getString("id");
                    upd.setLong(1, now);
                    upd.setString(2, landId);
                    upd.executeUpdate();
                    api.refreshLandCache(landId);
                }
            }
        } catch (Exception ignored) {}
    }

    private void processOwnershipUpkeep() {
        if (!configManager.upkeepEnabled()) return;
        long intervalMs = configManager.upkeepIntervalDays() * 86400_000L;
        long cutoff = Instant.now().toEpochMilli() - intervalMs;
        Money upkeep = configManager.upkeepAmount();
        try (Connection connection = database.getConnection();
             PreparedStatement sel = connection.prepareStatement("""
                     SELECT id, land_id, owner_uuid, upkeep_last_paid_at, purchased_at
                     FROM ownerships WHERE status='ACTIVE'
                     """)) {
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    String ownId = rs.getString("id");
                    String landId = rs.getString("land_id");
                    UUID owner = UUID.fromString(rs.getString("owner_uuid"));
                    long lastPaid = rs.getLong("upkeep_last_paid_at");
                    if (rs.wasNull()) lastPaid = rs.getLong("purchased_at");
                    if (lastPaid > cutoff) continue;

                    api.transactionService().executeCharge(
                            owner, landId, "OWNERSHIP", ownId, "UPKEEP", upkeep,
                            "upkeep:" + ownId + ":" + (lastPaid / intervalMs),
                            "Upkeep tax " + landId, false,
                            (conn, txId) -> {
                                try (PreparedStatement upd = conn.prepareStatement(
                                        "UPDATE ownerships SET upkeep_last_paid_at=?, upkeep_warnings=0 WHERE id=?")) {
                                    upd.setLong(1, Instant.now().toEpochMilli());
                                    upd.setString(2, ownId);
                                    upd.executeUpdate();
                                }
                            },
                            null);
                }
            }
        } catch (Exception ignored) {}
    }

    private boolean hasReminder(Connection connection, String rentalId, String key) throws java.sql.SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT 1 FROM land_reminders WHERE rental_id=? AND reminder_key=?")) {
            stmt.setString(1, rentalId);
            stmt.setString(2, key);
            try (ResultSet rs = stmt.executeQuery()) { return rs.next(); }
        }
    }

    private void markReminderSent(Connection connection, String rentalId, String key) throws java.sql.SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO land_reminders(id, rental_id, reminder_key, sent_at) VALUES(?,?,?,?)")) {
            stmt.setString(1, UUID.randomUUID().toString());
            stmt.setString(2, rentalId);
            stmt.setString(3, key);
            stmt.setLong(4, Instant.now().toEpochMilli());
            stmt.executeUpdate();
        }
    }
}
