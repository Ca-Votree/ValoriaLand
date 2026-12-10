package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

public final class PreLandPermissionChangeEvent extends Event implements Cancellable {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final UUID actor;
    private final UUID target;
    private final String landId;
    private final String role;
    private boolean cancelled;

    public PreLandPermissionChangeEvent(UUID actor, UUID target, String landId, String role) {
        super(!Bukkit.isPrimaryThread());
        this.actor = actor;
        this.target = target;
        this.landId = landId;
        this.role = role;
    }

    public UUID getActor() { return actor; }
    public UUID getTarget() { return target; }
    public String getLandId() { return landId; }
    public String getRole() { return role; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
