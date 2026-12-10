package vn.valoria.land.configuration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.Money;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;

public final class ConfigManager {
    private static final int CURRENT_CONFIG_VERSION = 1;
    private static final List<String> DEFAULT_RESOURCES = List.of(
            "config.yml",
            "settings/general.yml",
            "settings/rental.yml",
            "settings/ownership.yml",
            "settings/transfer.yml",
            "settings/economy.yml",
            "settings/protection.yml",
            "settings/geometry.yml",
            "settings/limits.yml",
            "settings/notifications.yml",
            "settings/block-rules.yml",
            "settings/block-aliases.yml",
            "land-types/business.yml",
            "land-types/farming.yml",
            "land-types/industrial.yml",
            "land-types/residential.yml",
            "gui/menu.yml",
            "messages/en_US.yml",
            "messages/vi_VN.yml");

    private final JavaPlugin plugin;
    private volatile Map<String, YamlConfiguration> runtimeConfigs = Map.of();

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized boolean load() {
        Map<String, YamlConfiguration> candidates = new LinkedHashMap<>();
        Map<String, String> originalConfigs = new LinkedHashMap<>();
        int oldConfigVersion = 0;
        try {
            for (String resource : DEFAULT_RESOURCES) {
                YamlConfiguration defaults = loadResource(resource);
                File file = new File(plugin.getDataFolder(), resource);
                YamlConfiguration candidate = new YamlConfiguration();
                if (file.isFile()) {
                    candidate.load(file);
                }
                if (resource.equals("config.yml")) {
                    oldConfigVersion = candidate.getInt("config-version", 0);
                }
                originalConfigs.put(resource, candidate.saveToString());
                mergeDefaults(candidate, defaults);
                candidates.put(resource, candidate);
            }
        } catch (IOException | InvalidConfigurationException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not load configuration file: " + exception.getMessage(), exception);
            return false;
        }

        YamlConfiguration candidate = candidates.get("config.yml");
        if (!validate(candidate)) {
            return false;
        }
        if (!validatePrices(candidates)) return false;
        if (oldConfigVersion > CURRENT_CONFIG_VERSION) {
            plugin.getLogger().log(Level.SEVERE, "Unsupported config-version: {0}", oldConfigVersion);
            return false;
        }
        candidate.set("config-version", CURRENT_CONFIG_VERSION);

        try {
            for (Map.Entry<String, YamlConfiguration> entry : candidates.entrySet()) {
                File file = new File(plugin.getDataFolder(), entry.getKey());
                String updated = entry.getValue().saveToString();
                if (!updated.equals(originalConfigs.get(entry.getKey()))) {
                    if (entry.getKey().equals("config.yml")
                            && oldConfigVersion < CURRENT_CONFIG_VERSION && file.isFile()) {
                        File backup = new File(file.getParentFile(), file.getName() + ".bak-" + Instant.now().toEpochMilli());
                        Files.copy(file.toPath(), backup.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
                    }
                    File parent = file.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IOException("Could not create configuration directory " + parent);
                    }
                    entry.getValue().save(file);
                }
            }
        } catch (IOException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not save merged configuration: " + exception.getMessage(), exception);
            return false;
        }

        runtimeConfigs = Map.copyOf(candidates);
        return true;
    }

    private boolean validate(YamlConfiguration candidate) {
        String databaseType = candidate.getString("database.type", "SQLITE").toUpperCase(Locale.ROOT);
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
        return true;
    }

    private boolean validatePrices(Map<String, YamlConfiguration> candidates) {
        try {
            int scale = candidates.getOrDefault("settings/economy.yml", new YamlConfiguration())
                    .getInt("currency-scale", 2);
            readMoney(candidates.get("config.yml"), "pricing.global-rental-price", "0", scale);
            readMoney(candidates.get("config.yml"), "pricing.global-sale-price", "0", scale);
            for (String type : List.of("business", "farming", "industrial", "residential")) {
                YamlConfiguration configuration = candidates.get("land-types/" + type + ".yml");
                readMoney(configuration, "rental.default-price", "0", scale);
                readMoney(configuration, "ownership.price", "0", scale);
            }
            return true;
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().severe("Invalid pricing configuration: " + exception.getMessage());
            return false;
        }
    }

    private Money readMoney(YamlConfiguration configuration, String path, String fallback, int scale) {
        String value = configuration.getString(path, fallback);
        try {
            return Money.of(new BigDecimal(value), scale);
        } catch (NumberFormatException | NullPointerException exception) {
            throw new IllegalArgumentException(path + " must be a non-negative decimal", exception);
        }
    }

    private YamlConfiguration loadResource(String path) throws IOException, InvalidConfigurationException {
        InputStream resource = plugin.getResource(path);
        if (resource == null) {
            throw new IOException("Missing bundled default " + path);
        }
        try (InputStreamReader reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            YamlConfiguration defaults = new YamlConfiguration();
            defaults.load(reader);
            return defaults;
        }
    }

    static void mergeDefaults(ConfigurationSection target, ConfigurationSection defaults) {
        for (String key : defaults.getKeys(false)) {
            ConfigurationSection defaultChild = defaults.getConfigurationSection(key);
            if (defaultChild != null) {
                ConfigurationSection targetChild = target.getConfigurationSection(key);
                if (targetChild == null && !target.contains(key)) {
                    targetChild = target.createSection(key);
                }
                if (targetChild != null) {
                    mergeDefaults(targetChild, defaultChild);
                }
            } else if (!target.contains(key)) {
                target.set(key, defaults.get(key));
            }
        }
    }

    public YamlConfiguration config() { return config("config.yml"); }
    public YamlConfiguration config(String path) { return runtimeConfigs.getOrDefault(path, new YamlConfiguration()); }
    public YamlConfiguration settings(String name) { return config("settings/" + name + ".yml"); }
    public YamlConfiguration landType(String typeId) { return config("land-types/" + typeId + ".yml"); }

    public int currencyScale() {
        return Math.min(Math.max(0, settings("economy").getInt("currency-scale", 2)), 9);
    }

    public long txRateLimitMillis() {
        return Math.max(0L, settings("economy").getLong("rate-limit-millis", 750L));
    }

    public String defaultLanguage() { return config().getString("language.default", "vi_VN"); }
    public boolean playerSelectableLanguage() { return config().getBoolean("language.player-selectable", true); }

    public List<String> supportedLanguages() {
        List<String> supported = config().getStringList("language.supported");
        return supported.isEmpty() ? List.of("vi_VN", "en_US") : List.copyOf(supported);
    }

    public String economyProvider() { return config().getString("economy.provider", "VAULT").toUpperCase(Locale.ROOT); }
    public String landName(String landId, String fallback) { return config().getString("land-names." + landId, fallback); }
    public Money globalRentalPrice() { return readMoney(config(), "pricing.global-rental-price", "0", currencyScale()); }
    public Money globalSalePrice() { return readMoney(config(), "pricing.global-sale-price", "0", currencyScale()); }
    public Money typeRentalPrice(String landType) { return typePrice(landType, "rental.default-price"); }
    public Money typeSalePrice(String landType) { return typePrice(landType, "ownership.price"); }

    private Money typePrice(String landType, String path) {
        if (landType == null || !landType.matches("[a-z0-9_-]{3,64}")) {
            throw new IllegalArgumentException("Invalid land type id");
        }
        return readMoney(config("land-types/" + landType + ".yml"), path, "0", currencyScale());
    }

    public Map<String, String> worldGuardFlags(String landType) {
        if (landType == null || !landType.matches("[a-z0-9_-]{3,64}")) {
            throw new IllegalArgumentException("Invalid land type id");
        }
        ConfigurationSection flags = config("land-types/" + landType + ".yml")
                .getConfigurationSection("protection.flags");
        if (flags == null) return Map.of();
        Map<String, String> configured = new LinkedHashMap<>();
        for (String flag : flags.getKeys(false)) {
            String value = flags.getString(flag);
            if (value == null) {
                throw new IllegalArgumentException("WorldGuard flag value must be text: " + flag);
            }
            configured.put(flag.toLowerCase(Locale.ROOT), value.toLowerCase(Locale.ROOT));
        }
        return Map.copyOf(configured);
    }

    public boolean landNoticesEnabled() { return config().getBoolean("land-notices.enabled", true); }
    public boolean notifyLandOwner() { return config().getBoolean("land-notices.notify-owner", true); }

    public int maxTotalRentalDays() { return settings("rental").getInt("duration.max-total-days", 180); }
    public int graceDays() { return Math.max(0, settings("rental").getInt("expiration.grace-days", 7)); }
    public boolean retrievalAccess() { return settings("rental").getBoolean("expiration.retrieval-access", true); }
    public int autoReleaseAfterDays() { return Math.max(0, settings("rental").getInt("expiration.auto-release-after-days", 0)); }
    public boolean pauseTimerOnDisable() { return settings("rental").getBoolean("expiration.pause-timer-on-disable", false); }
    public boolean pauseTimerOnMaintenance() { return settings("rental").getBoolean("expiration.pause-timer-on-maintenance", true); }
    public int autoRenewBeforeHours() { return Math.max(1, settings("rental").getInt("renewal.auto-renew-before-hours", 12)); }
    public String refundMode() { return settings("rental").getString("refund.refund-mode", "NONE").toUpperCase(Locale.ROOT); }
    public String depositRefundMode() { return settings("rental").getString("refund.deposit-refund", "ALWAYS").toUpperCase(Locale.ROOT); }

    public List<Integer> reminderThresholdsHours() {
        List<Integer> list = settings("notifications").getIntegerList("reminders.thresholds-hours");
        return list.isEmpty() ? List.of(168, 24, 1) : list;
    }

    public boolean resaleEnabled() { return settings("ownership").getBoolean("resale.enabled", true); }
    public double resalePercent() { return settings("ownership").getDouble("resale.percent", 70.0); }
    public boolean upkeepEnabled() { return settings("ownership").getBoolean("upkeep.enabled", false); }
    public int upkeepIntervalDays() { return Math.max(1, settings("ownership").getInt("upkeep.interval-days", 30)); }
    public Money upkeepAmount() { return readMoney(settings("ownership"), "upkeep.amount", "500", currencyScale()); }
    public int upkeepGraceDays() { return Math.max(1, settings("ownership").getInt("upkeep.grace-days", 7)); }

    public boolean transferEnabled() { return settings("transfer").getBoolean("enabled", true); }
    public int transferCooldownSeconds() { return Math.max(0, settings("transfer").getInt("cooldown-seconds", 60)); }
    public int transferExpirationSeconds() { return Math.max(30, settings("transfer").getInt("expiration-seconds", 300)); }
    public double transferFeePercent() { return Math.max(0.0, settings("transfer").getDouble("fee-percent", 5.0)); }
    public Money transferFixedFee() { return readMoney(settings("transfer"), "fixed-fee", "0", currencyScale()); }
    public String depositOnTransfer() { return settings("transfer").getString("deposit-on-transfer", "MOVE").toUpperCase(Locale.ROOT); }

    public long minArea() { return Math.max(1L, settings("geometry").getLong("min-area", 4L)); }
    public long maxArea() { return Math.max(1L, settings("geometry").getLong("max-area", 1_000_000L)); }
    public int maxVertices() { return Math.max(3, settings("geometry").getInt("max-vertices", 64)); }
    public boolean defaultFullHeight() { return settings("geometry").getBoolean("default-full-height", true); }
    public int defaultMinY() { return settings("geometry").getInt("default-min-y", -64); }
    public int defaultMaxY() { return settings("geometry").getInt("default-max-y", 319); }
    public boolean worldBorderCheck() { return settings("geometry").getBoolean("world-border-check", true); }
    public boolean worldEditSelectionEnabled() { return settings("geometry").getBoolean("worldedit-selection-adapter", true); }

    public int teleportCooldownSeconds() { return Math.max(0, settings("general").getInt("general.teleport-cooldown-seconds", 5)); }
    public int landNameMaxLength() { return Math.max(8, settings("general").getInt("general.land-name-max-length", 48)); }
    public boolean discordEnabled() { return settings("notifications").getBoolean("discord.enabled", false); }
    public String discordWebhookUrl() { return settings("notifications").getString("discord.webhook-url", ""); }
}
