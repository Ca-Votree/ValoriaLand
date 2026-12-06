package vn.valoria.land.localization;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.configuration.ConfigManager;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class MessageService {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final List<String> LANGUAGES = List.of("vi_VN", "en_US");
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final NamespacedKey languageKey;
    private final NamespacedKey languageDefaultKey;
    private volatile Map<String, YamlConfiguration> languages = Map.of();
    private volatile Map<String, YamlConfiguration> customOverrides = Map.of();
    private final Set<String> missingKeys = ConcurrentHashMap.newKeySet();
    private final Map<String, Component> parsedComponents = Collections.synchronizedMap(
            new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Component> eldest) {
                    return size() > 512;
                }
            });

    public MessageService(JavaPlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.languageKey = new NamespacedKey(plugin, "language");
        this.languageDefaultKey = new NamespacedKey(plugin, "language-default");
        reload();
    }

    public synchronized boolean reload() {
        Map<String, YamlConfiguration> nextLanguages = new LinkedHashMap<>();
        Map<String, YamlConfiguration> nextCustomOverrides = new LinkedHashMap<>();
        try {
            for (String language : LANGUAGES) {
                YamlConfiguration bundle = configManager.config("messages/" + language + ".yml");
                if (bundle.getKeys(false).isEmpty()) {
                    throw new IOException("No configured messages found for " + language);
                }
                nextLanguages.put(language, bundle);

                File customFile = new File(plugin.getDataFolder(), "messages/custom/" + language + ".yml");
                if (customFile.isFile()) {
                    YamlConfiguration custom = new YamlConfiguration();
                    custom.load(customFile);
                    nextCustomOverrides.put(language, custom);
                }
            }
        } catch (IOException | InvalidConfigurationException exception) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Could not reload localization; keeping the previous messages: " + exception.getMessage(), exception);
            return false;
        }

        languages = Map.copyOf(nextLanguages);
        customOverrides = Map.copyOf(nextCustomOverrides);
        synchronized (parsedComponents) {
            parsedComponents.clear();
        }
        return true;
    }

    public String get(Player player, String key) {
        String playerLanguage = playerLanguage(player);
        String language = playerLanguage == null ? defaultLanguage() : playerLanguage;
        return getFromBundle(language, key);
    }

    public String get(CommandSender sender, String key) {
        return sender instanceof Player player ? get(player, key) : getFromBundle(defaultLanguage(), key);
    }

    private String getFromBundle(String language, String key) {
        String template = resolveMessage(customOverrides, languages, key, language, defaultLanguage());
        if (template != null) {
            return template;
        }
        if (missingKeys.add(key)) {
            plugin.getLogger().warning("Missing localization key '" + key + "'; using fallback text.");
        }
        return "Message unavailable.";
    }

    static String resolveMessage(
            Map<String, YamlConfiguration> custom,
            Map<String, YamlConfiguration> bundles,
            String key,
            String requestedLanguage,
            String defaultLanguage) {
        Set<String> fallbackOrder = new LinkedHashSet<>(List.of(requestedLanguage, defaultLanguage, "en_US"));
        for (String language : fallbackOrder) {
            YamlConfiguration override = custom.get(language);
            if (override != null && override.isString(key)) {
                return override.getString(key);
            }
            YamlConfiguration bundle = bundles.get(language);
            if (bundle != null && bundle.isString(key)) {
                return bundle.getString(key);
            }
        }
        return null;
    }

    public String language(Player player) {
        String playerLanguage = playerLanguage(player);
        return playerLanguage == null ? defaultLanguage() : playerLanguage;
    }

    public boolean setLanguage(Player player, String language) {
        if (!configManager.playerSelectableLanguage()) return false;
        String supportedLanguage = configManager.supportedLanguages().stream()
                .filter(supported -> supported.equalsIgnoreCase(language))
                .filter(languages::containsKey)
                .findFirst().orElse(null);
        if (supportedLanguage == null) return false;
        player.getPersistentDataContainer().set(languageKey, PersistentDataType.STRING, supportedLanguage);
        player.getPersistentDataContainer().set(
                languageDefaultKey, PersistentDataType.STRING, defaultLanguage());
        return true;
    }

    public void resetLanguage(Player player) {
        player.getPersistentDataContainer().remove(languageKey);
        player.getPersistentDataContainer().remove(languageDefaultKey);
    }

    private String playerLanguage(Player player) {
        if (!configManager.playerSelectableLanguage()) {
            resetLanguage(player);
            return null;
        }
        var data = player.getPersistentDataContainer();
        String selectedLanguage = data.get(languageKey, PersistentDataType.STRING);
        if (selectedLanguage == null) return null;
        String defaultAtSelection = data.get(languageDefaultKey, PersistentDataType.STRING);
        if (!configManager.supportedLanguages().contains(selectedLanguage)
                || !languages.containsKey(selectedLanguage)
                || !defaultLanguage().equals(defaultAtSelection)) {
            resetLanguage(player);
            return null;
        }
        return selectedLanguage;
    }

    private String defaultLanguage() {
        String configuredLanguage = configManager.defaultLanguage();
        return configManager.supportedLanguages().contains(configuredLanguage)
                && languages.containsKey(configuredLanguage) ? configuredLanguage : "en_US";
    }

    public boolean playerSelectableLanguage() {
        return configManager.playerSelectableLanguage();
    }

    public java.util.List<String> supportedLanguages() {
        return configManager.supportedLanguages().stream()
                .filter(languages::containsKey)
                .toList();
    }

    public void send(Player player, String key, Map<String, String> placeholders) {
        send((CommandSender) player, key, placeholders);
    }

    public void send(CommandSender sender, String key, Map<String, String> placeholders) {
        String text = get(sender, key);
        for (Map.Entry<String, String> placeholder : placeholders.entrySet()) {
            text = text.replace("{" + placeholder.getKey() + "}", escapeUserInput(placeholder.getValue()));
        }
        sender.sendMessage(parsedComponent(text));
    }

    public void send(Player player, String key) {
        send(player, key, Map.of());
    }

    public void send(CommandSender sender, String key) {
        send(sender, key, Map.of());
    }

    public Component component(Player player, String key) {
        return parsedComponent(get(player, key));
    }

    private Component parsedComponent(String text) {
        synchronized (parsedComponents) {
            return parsedComponents.computeIfAbsent(text, MINI_MESSAGE::deserialize);
        }
    }

    public static String escapeUserInput(String input) {
        return MINI_MESSAGE.escapeTags(input);
    }
}
