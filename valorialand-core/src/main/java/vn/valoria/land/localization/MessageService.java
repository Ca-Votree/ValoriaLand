package vn.valoria.land.localization;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.configuration.ConfigManager;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

public final class MessageService {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final Map<String, YamlConfiguration> languages = new HashMap<>();

    public MessageService(JavaPlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        reload();
    }

    public synchronized void reload() {
        languages.clear();
        load("vi_VN");
        load("en_US");
    }

    private void load(String language) {
        File file = new File(plugin.getDataFolder(), "messages/" + language + ".yml");
        if (!file.exists()) plugin.saveResource("messages/" + language + ".yml", false);
        languages.put(language, YamlConfiguration.loadConfiguration(file));
    }

    public String get(Player player, String key) {
        String language = configManager.defaultLanguage();
        YamlConfiguration bundle = languages.getOrDefault(language, languages.get("en_US"));
        String template = bundle == null ? key : bundle.getString(key, key);
        return template;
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
