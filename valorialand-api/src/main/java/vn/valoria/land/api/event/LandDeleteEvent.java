package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public final class LandDeleteEvent extends Event {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final String landId;

    public LandDeleteEvent(String landId) {
        super(!Bukkit.isPrimaryThread());
        this.landId = landId;
    }

    public String getLandId() { return landId; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
