package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class PreLandCreateEvent extends Event implements Cancellable {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final @Nullable Player actor;
    private final String landId;
    private final String worldName;
    private boolean cancelled;

    public PreLandCreateEvent(@Nullable Player actor, String landId, String worldName) {
        super(!Bukkit.isPrimaryThread());
        this.actor = actor;
        this.landId = landId;
        this.worldName = worldName;
    }

    public @Nullable Player getActor() { return actor; }
    public String getLandId() { return landId; }
    public String getWorldName() { return worldName; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
