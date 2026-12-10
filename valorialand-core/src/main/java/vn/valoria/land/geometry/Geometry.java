package vn.valoria.land.geometry;

import org.bukkit.Location;
import vn.valoria.land.api.model.LandGeometry;

public sealed interface Geometry extends LandGeometry permits RectangleGeometry, PolygonGeometry {
    String worldName();

    default boolean contains(Location location) {
        if (location == null || location.getWorld() == null) return false;
        if (!worldName().equals(location.getWorld().getName())) return false;
        return contains(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    default long calculateArea() {
        return getBlockArea();
    }

    default boolean overlaps(Geometry other) {
        return intersects(other);
    }
}
