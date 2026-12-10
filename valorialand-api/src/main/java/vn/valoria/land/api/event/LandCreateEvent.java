package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public final class LandCreateEvent extends Event {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final String landId;
    private final String worldName;

    public LandCreateEvent(String landId, String worldName) {
        super(!Bukkit.isPrimaryThread());
        this.landId = landId;
        this.worldName = worldName;
    }

    public String getLandId() { return landId; }
    public String getWorldName() { return worldName; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
