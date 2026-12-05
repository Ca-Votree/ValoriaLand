package vn.valoria.land.integration;

import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class PlaceholderExpansion extends me.clip.placeholderapi.expansion.PlaceholderExpansion {
    private final String pluginVersion;

    public PlaceholderExpansion(String pluginVersion) {
        this.pluginVersion = pluginVersion;
    }

    @Override public @NotNull String getIdentifier() { return "valorialand"; }
    @Override public @NotNull String getAuthor() { return "Valoria Development Team"; }
    @Override public @NotNull String getVersion() { return pluginVersion; }
    @Override public boolean persist() { return true; }

    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        return switch (params) {
            case "server_total" -> "0";
            case "server_available" -> "0";
            case "server_rented" -> "0";
            case "server_owned" -> "0";
            case "server_expired" -> "0";
            default -> null;
        };
    }
}
