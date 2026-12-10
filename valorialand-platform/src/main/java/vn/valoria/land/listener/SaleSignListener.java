package vn.valoria.land.listener;

import net.kyori.adventure.text.Component;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.database.SaleSignRepository;
import vn.valoria.land.gui.GuiEngine;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.permission.PermissionNodes;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.util.Sync;

import java.util.Locale;
import java.util.Optional;

/**
 * Handles [ValoriaLand] sale/rent signs (v2.1).
 */
public final class SaleSignListener implements Listener {
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final GuiEngine guiEngine;
    private final MessageService messages;
    private final SaleSignRepository signRepository;

    public SaleSignListener(JavaPlugin plugin, ValoriaLandApiImpl api, GuiEngine guiEngine,
                            MessageService messages, SaleSignRepository signRepository) {
        this.plugin = plugin;
        this.api = api;
        this.guiEngine = guiEngine;
        this.messages = messages;
        this.signRepository = signRepository;
    }

    @EventHandler(ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        String line0 = event.getLine(0);
        if (line0 == null || !line0.equalsIgnoreCase("[ValoriaLand]")) return;
        Player player = event.getPlayer();
        if (!player.hasPermission(PermissionNodes.ADMIN_EDIT)) {
            event.setCancelled(true);
            messages.send(player, "general.no_permission");
            return;
        }
        String landId = event.getLine(1);
        if (landId == null || landId.isBlank()) return;
        String normId = landId.trim().toLowerCase(Locale.ROOT);
        Optional<Land> landOpt = api.getCachedLand(normId);
        if (landOpt.isEmpty()) {
            messages.send(player, "general.unknown_land");
            return;
        }
        Land land = landOpt.get();
        Block block = event.getBlock();
        signRepository.save(new SaleSignRepository.SaleSignRecord(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ(), normId));
        event.line(0, Component.text("[ValoriaLand]"));
        event.line(1, Component.text(land.id()));
        event.line(2, Component.text(land.status().name()));
        event.line(3, Component.text(api.formatAmount(land.rentalPrice())));
    }

    @EventHandler(ignoreCancelled = true)
    public void onSignInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block block = event.getClickedBlock();
        if (block == null || !(block.getState() instanceof Sign)) return;
        Player player = event.getPlayer();
        signRepository.findLandAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ())
                .thenAccept(opt -> opt.ifPresent(landId -> Sync.main(plugin, () -> {
                    if (player.isOnline()) guiEngine.openMenu(player, "land-detail", landId);
                })));
    }

    @EventHandler(ignoreCancelled = true)
    public void onSignBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (!(block.getState() instanceof Sign)) return;
        signRepository.delete(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }
}
