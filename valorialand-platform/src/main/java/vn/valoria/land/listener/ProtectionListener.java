package vn.valoria.land.listener;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import vn.valoria.land.api.model.LandPermission;
import vn.valoria.land.service.ValoriaLandApiImpl;

public final class ProtectionListener implements Listener {
    private final ValoriaLandApiImpl api;

    public ProtectionListener(ValoriaLandApiImpl api) {
        this.api = api;
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!api.getPermissionAPI().hasPermission(event.getPlayer().getUniqueId(),
                event.getBlock().getLocation(), LandPermission.PLACE)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!api.getPermissionAPI().hasPermission(event.getPlayer().getUniqueId(),
                event.getBlock().getLocation(), LandPermission.BREAK)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getClickedBlock() != null
                && !api.getPermissionAPI().hasPermission(event.getPlayer().getUniqueId(),
                event.getClickedBlock().getLocation(), LandPermission.INTERACT)) {
            event.setCancelled(true);
        }
    }
}
