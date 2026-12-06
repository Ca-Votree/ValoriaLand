package vn.valoria.land.listener;

import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import vn.valoria.land.service.WorldGuardLandService;

/** Reconciles mapped regions when worlds become available and reports unloads without changing DB state. */
public final class WorldGuardWorldListener implements Listener {
    private final WorldGuardLandService regions;

    public WorldGuardWorldListener(WorldGuardLandService regions) {
        this.regions = regions;
    }

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        regions.worldLoaded(event.getWorld());
    }

    @EventHandler(ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        World world = event.getWorld();
        regions.worldUnloaded(world);
    }
}
