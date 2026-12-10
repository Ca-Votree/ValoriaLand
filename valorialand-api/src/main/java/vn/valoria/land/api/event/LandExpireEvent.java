package vn.valoria.land.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import vn.valoria.land.api.model.LockPhase;

import java.util.UUID;

public final class LandExpireEvent extends Event {
    private static final HandlerList HANDLER_LIST = new HandlerList();
    private final String landId;
    private final UUID tenantId;
    private final LockPhase lockPhase;

    public LandExpireEvent(String landId, UUID tenantId, LockPhase lockPhase) {
        super(!Bukkit.isPrimaryThread());
        this.landId = landId;
        this.tenantId = tenantId;
        this.lockPhase = lockPhase;
    }

    public String getLandId() { return landId; }
    public UUID getTenantId() { return tenantId; }
    public LockPhase getLockPhase() { return lockPhase; }
    @Override public @NotNull HandlerList getHandlers() { return HANDLER_LIST; }
    public static HandlerList getHandlerList() { return HANDLER_LIST; }
}
