package vn.valoria.land.listener;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.gui.GuiEngine;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.util.Sync;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class PlayerChatPatternCaptureListener implements Listener {
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final GuiEngine guiEngine;
    private final MessageService messages;
    private final Map<UUID, String> pendingLandIds = new ConcurrentHashMap<>();

    public PlayerChatPatternCaptureListener(
            JavaPlugin plugin, ValoriaLandApiImpl api, GuiEngine guiEngine, MessageService messages) {
        this.plugin = plugin;
        this.api = api;
        this.guiEngine = guiEngine;
        this.messages = messages;
    }

    public void beginCapture(Player player, String landId) {
        pendingLandIds.put(player.getUniqueId(), landId);
        messages.send(player, "blocks.chat_prompt");
    }

    @EventHandler
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        String landId = pendingLandIds.remove(player.getUniqueId());
        if (landId == null) return;
        event.setCancelled(true);

        String pattern = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        if (pattern.equalsIgnoreCase("cancel")) {
            Sync.main(plugin, () -> {
                if (!player.isOnline()) return;
                messages.send(player, "blocks.chat_cancelled");
                guiEngine.openMenu(player, "block-rules", landId);
            });
            return;
        }

        api.addLandBlockRuleForAllActions(landId, pattern).whenComplete((saved, error) -> Sync.main(plugin, () -> {
            if (!player.isOnline()) return;
            if (error != null) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not save block pattern for land " + landId, error);
                messages.send(player, "general.error");
            } else if (Boolean.TRUE.equals(saved)) {
                messages.send(player, "blocks.rule_saved", Map.of("land_id", landId));
            } else {
                messages.send(player, "blocks.pattern_invalid");
            }
            guiEngine.openMenu(player, "block-rules", landId);
        }));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pendingLandIds.remove(event.getPlayer().getUniqueId());
    }
}
