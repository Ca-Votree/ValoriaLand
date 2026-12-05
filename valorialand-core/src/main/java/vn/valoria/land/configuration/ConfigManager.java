package vn.valoria.land.configuration;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

public final class ConfigManager {
    private final JavaPlugin plugin;
    private volatile YamlConfiguration runtimeConfig;

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized boolean load() {
        YamlConfiguration candidate = YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "config.yml"));
        String databaseType = candidate.getString("database.type", "SQLITE").toUpperCase();
        if (!databaseType.equals("SQLITE") && !databaseType.equals("MYSQL")) {
            plugin.getLogger().log(Level.SEVERE, "Invalid database.type: {0}", databaseType);
            return false;
        }
        String economyProvider = candidate.getString("economy.provider", "VAULT").toUpperCase(Locale.ROOT);
        if (!economyProvider.equals("VAULT") && !economyProvider.equals("NONE")) {
            plugin.getLogger().log(Level.SEVERE, "Invalid economy.provider: {0}", economyProvider);
            return false;
        }
        if (candidate.getInt("performance.cache-expire-seconds", 300) < 1) {
            plugin.getLogger().severe("performance.cache-expire-seconds must be greater than zero.");
            return false;
        }
        runtimeConfig = candidate;
        loadDirectory("settings");
        loadDirectory("land-types");
        loadDirectory("gui");
        return true;
    }

    private void loadDirectory(String directory) {
        File folder = new File(plugin.getDataFolder(), directory);
        if (!folder.exists() && !folder.mkdirs()) {
            plugin.getLogger().log(Level.WARNING, "Could not create configuration directory: {0}", folder);
        }
    }

    public YamlConfiguration config() {
        YamlConfiguration snapshot = runtimeConfig;
        return snapshot == null ? YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), "config.yml")) : snapshot;
    }

    public String defaultLanguage() {
        return config().getString("language.default", "vi_VN");
    }

    public boolean playerSelectableLanguage() {
        return config().getBoolean("language.player-selectable", true);
    }

    public List<String> supportedLanguages() {
        List<String> supported = config().getStringList("language.supported");
        return supported.isEmpty() ? List.of("vi_VN", "en_US") : List.copyOf(supported);
    }

    public String economyProvider() {
        return config().getString("economy.provider", "VAULT").toUpperCase(Locale.ROOT);
    }

    public String landName(String landId, String fallback) {
        return config().getString("land-names." + landId, fallback);
    }

    public boolean landNoticesEnabled() {
        return config().getBoolean("land-notices.enabled", true);
    }

    public boolean notifyLandOwner() {
        return config().getBoolean("land-notices.notify-owner", true);
    }
}
