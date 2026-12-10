package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

public final class LandRenewEvent extends Event {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final UUID playerId;
    private final String landId;
    private final int days;

    public LandRenewEvent(UUID playerId, String landId, int days) {
        super(!Bukkit.isPrimaryThread());
        this.playerId = playerId;
        this.landId = landId;
        this.days = days;
    }

    public UUID getPlayerId() { return playerId; }
    public String getLandId() { return landId; }
    public int getDays() { return days; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
