package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

public final class PreLandRentEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final String landId;
    private boolean cancelled;

    public PreLandRentEvent(Player player, String landId) {
        super(player, !Bukkit.isPrimaryThread());
        this.landId = landId;
    }

    public String getLandId() { return landId; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
