package vn.valoria.land.localization;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.NamespacedKey;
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
    private final Map<String, YamlConfiguration> languages = new HashMap<>();
    private YamlConfiguration fallbackLanguage;

    public MessageService(JavaPlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.languageKey = new NamespacedKey(plugin, "language");
        reload();
    }

    public synchronized void reload() {
        languages.clear();
        load("vi_VN");
        load("en_US");
        try (InputStream input = plugin.getResource("messages/en_US.yml")) {
            if (input == null) throw new IllegalStateException("Bundled English messages are missing.");
            fallbackLanguage = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load bundled English messages.", exception);
        }
    }

    private void load(String language) {
        File file = new File(plugin.getDataFolder(), "messages/" + language + ".yml");
        if (!file.exists()) plugin.saveResource("messages/" + language + ".yml", false);
        languages.put(language, YamlConfiguration.loadConfiguration(file));
    }

    public String get(Player player, String key) {
        String playerLanguage = configManager.playerSelectableLanguage()
                ? player.getPersistentDataContainer().get(languageKey, PersistentDataType.STRING) : null;
        String language = playerLanguage == null ? configManager.defaultLanguage() : playerLanguage;
        YamlConfiguration bundle = languages.getOrDefault(language, languages.get("en_US"));
        String template = bundle == null ? null : bundle.getString(key);
        if (template == null && fallbackLanguage != null) template = fallbackLanguage.getString(key);
        return template == null ? key : template;
    }

    public String language(Player player) {
        String playerLanguage = configManager.playerSelectableLanguage()
                ? player.getPersistentDataContainer().get(languageKey, PersistentDataType.STRING) : null;
        return playerLanguage != null && languages.containsKey(playerLanguage)
                ? playerLanguage
                : languages.containsKey(configManager.defaultLanguage())
                ? configManager.defaultLanguage() : "en_US";
    }

    public boolean setLanguage(Player player, String language) {
        if (!configManager.playerSelectableLanguage()
                || !configManager.supportedLanguages().contains(language)
                || !languages.containsKey(language)) {
            return false;
        }
        player.getPersistentDataContainer().set(languageKey, PersistentDataType.STRING, language);
        return true;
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
        String text = get(player, key);
        for (Map<String, String> entry : java.util.List.of(placeholders)) {
            for (Map.Entry<String, String> placeholder : entry.entrySet()) {
                text = text.replace("{" + placeholder.getKey() + "}", placeholder.getValue());
            }
        }
        player.sendMessage(MiniMessage.miniMessage().deserialize(text));
    }

    public void send(Player player, String key) {
        send(player, key, Map.of());
    }

    public Component component(Player player, String key) {
        return MiniMessage.miniMessage().deserialize(get(player, key));
    }
}
