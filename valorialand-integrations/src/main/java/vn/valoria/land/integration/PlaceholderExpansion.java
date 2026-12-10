package vn.valoria.land.integration;

import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * PlaceholderAPI expansion backed strictly by in-memory cache (no DB queries on TAB/scoreboard refresh).
 */
public final class PlaceholderExpansion extends me.clip.placeholderapi.expansion.PlaceholderExpansion {
    public interface DataSource {
        String resolve(UUID playerId, String worldName, Integer blockX, Integer blockY, Integer blockZ, String params);
    }

    private final String pluginVersion;
    private final DataSource dataSource;

    public PlaceholderExpansion(String pluginVersion) {
        this(pluginVersion, null);
    }

    public PlaceholderExpansion(String pluginVersion, DataSource dataSource) {
        this.pluginVersion = pluginVersion;
        this.dataSource = dataSource;
    }

    @Override public @NotNull String getIdentifier() { return "valorialand"; }
    @Override public @NotNull String getAuthor() { return "Valoria Development Team"; }
    @Override public @NotNull String getVersion() { return pluginVersion; }
    @Override public boolean persist() { return true; }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        if (dataSource != null) {
            UUID pid = player == null ? null : player.getUniqueId();
            String world = null;
            Integer x = null, y = null, z = null;
            if (player != null && player.isOnline() && player.getPlayer() != null) {
                var loc = player.getPlayer().getLocation();
                if (loc.getWorld() != null) {
                    world = loc.getWorld().getName();
                    x = loc.getBlockX();
                    y = loc.getBlockY();
                    z = loc.getBlockZ();
                }
            }
            String resolved = dataSource.resolve(pid, world, x, y, z, params);
            if (resolved != null) return resolved;
        }
        return switch (params) {
            case "server_total", "server_available", "server_rented", "server_owned", "server_expired" -> "0";
            default -> null;
        };
    }
}
