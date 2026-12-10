package vn.valoria.land.service;

import vn.valoria.land.configuration.ConfigManager;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.logging.Logger;

/**
 * Optional asynchronous Discord webhook notifier (spec section 36 / v2.2).
 */
public final class DiscordWebhookService {
    private final ConfigManager configManager;
    private final Logger logger;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public DiscordWebhookService(ConfigManager configManager, Logger logger) {
        this.configManager = configManager;
        this.logger = logger;
    }

    public void sendEvent(String eventType, String title, String description) {
        if (!configManager.discordEnabled()) return;
        String url = configManager.discordWebhookUrl();
        if (url == null || url.isBlank()) return;
        List<String> enabledEvents = configManager.settings("notifications").getStringList("discord.events");
        if (!enabledEvents.isEmpty() && !enabledEvents.contains(eventType)) return;

        String payload = "{\"embeds\":[{\"title\":" + json(title)
                + ",\"description\":" + json(description) + ",\"color\":15844367}]}";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .exceptionally(err -> {
                        logger.warning("Discord webhook failed: " + err.getMessage());
                        return null;
                    });
        } catch (IllegalArgumentException exception) {
            logger.warning("Invalid Discord webhook URL: " + exception.getMessage());
        }
    }

    private static String json(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "") + "\"";
    }
}
