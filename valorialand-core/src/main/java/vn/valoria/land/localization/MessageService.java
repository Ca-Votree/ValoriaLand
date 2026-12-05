package vn.valoria.land.localization;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.configuration.ConfigManager;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public final class MessageService {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final NamespacedKey languageKey;
    private final NamespacedKey languageDefaultKey;
    private final Map<String, YamlConfiguration> languages = new HashMap<>();
    private final Map<String, YamlConfiguration> bundledLanguages = new HashMap<>();

    public MessageService(JavaPlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.languageKey = new NamespacedKey(plugin, "language");
        this.languageDefaultKey = new NamespacedKey(plugin, "language-default");
        reload();
    }

    public synchronized void reload() {
        languages.clear();
        bundledLanguages.clear();
        bundledLanguages.put("vi_VN", loadBundled("vi_VN"));
        bundledLanguages.put("en_US", loadBundled("en_US"));
        load("vi_VN");
        load("en_US");
    }

    private void load(String language) {
        File file = new File(plugin.getDataFolder(), "messages/" + language + ".yml");
        if (!file.exists()) plugin.saveResource("messages/" + language + ".yml", false);
        YamlConfiguration bundle = YamlConfiguration.loadConfiguration(file);
        YamlConfiguration defaults = bundledLanguages.get(language);
        for (String key : defaults.getKeys(true)) {
            if (!defaults.isConfigurationSection(key) && !bundle.contains(key)) {
                bundle.set(key, defaults.get(key));
            }
        }
        languages.put(language, bundle);
    }

    private YamlConfiguration loadBundled(String language) {
        try (InputStream input = plugin.getResource("messages/" + language + ".yml")) {
            if (input == null) throw new IllegalStateException("Bundled messages are missing: " + language);
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load bundled messages: " + language, exception);
        }
    }

    public String get(Player player, String key) {
        String playerLanguage = playerLanguage(player);
        String language = playerLanguage == null ? defaultLanguage() : playerLanguage;
        return getFromBundle(languages.getOrDefault(language, languages.get("en_US")), key);
    }

    public String get(CommandSender sender, String key) {
        return sender instanceof Player player ? get(player, key) : getFromBundle(
                languages.getOrDefault(defaultLanguage(), languages.get("en_US")), key);
    }

    private String getFromBundle(YamlConfiguration bundle, String key) {
        String template = bundle == null ? null : bundle.getString(key);
        return template == null ? key : template;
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
        for (Map<String, String> entry : java.util.List.of(placeholders)) {
            for (Map.Entry<String, String> placeholder : entry.entrySet()) {
                text = text.replace("{" + placeholder.getKey() + "}", placeholder.getValue());
            }
        }
        sender.sendMessage(MiniMessage.miniMessage().deserialize(text));
    }

    public void send(Player player, String key) {
        send(player, key, Map.of());
    }

    public void send(CommandSender sender, String key) {
        send(sender, key, Map.of());
    }

    public Component component(Player player, String key) {
        return MiniMessage.miniMessage().deserialize(get(player, key));
    }
}
