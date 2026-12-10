package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public final class PreLandPurchaseEvent extends Event implements Cancellable {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final Player player;
    private final String landId;
    private boolean cancelled;

    public PreLandPurchaseEvent(Player player, String landId) {
        super(!Bukkit.isPrimaryThread());
        this.player = player;
        this.landId = landId;
    }

    public Player getPlayer() { return player; }
    public String getLandId() { return landId; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
