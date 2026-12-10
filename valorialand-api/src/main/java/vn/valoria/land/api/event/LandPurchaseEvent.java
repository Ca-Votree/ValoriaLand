package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

public final class LandPurchaseEvent extends Event {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final UUID playerId;
    private final String landId;

    public LandPurchaseEvent(UUID playerId, String landId) {
        super(!Bukkit.isPrimaryThread());
        this.playerId = playerId;
        this.landId = landId;
    }

    public UUID getPlayerId() { return playerId; }
    public String getLandId() { return landId; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
