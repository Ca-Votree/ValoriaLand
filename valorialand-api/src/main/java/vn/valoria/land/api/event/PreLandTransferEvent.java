package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

public final class PreLandTransferEvent extends Event implements Cancellable {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final UUID fromPlayer;
    private final UUID toPlayer;
    private final String landId;
    private boolean cancelled;

    public PreLandTransferEvent(UUID fromPlayer, UUID toPlayer, String landId) {
        super(!Bukkit.isPrimaryThread());
        this.fromPlayer = fromPlayer;
        this.toPlayer = toPlayer;
        this.landId = landId;
    }

    public UUID getFromPlayer() { return fromPlayer; }
    public UUID getToPlayer() { return toPlayer; }
    public String getLandId() { return landId; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
