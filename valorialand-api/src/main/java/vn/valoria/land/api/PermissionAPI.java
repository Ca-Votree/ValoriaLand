package vn.valoria.land.api;

import vn.valoria.land.api.model.LandPermission;
import org.bukkit.Location;
import java.util.UUID;

public interface PermissionAPI {
    boolean hasPermission(UUID player, Location location, LandPermission permission);
}
