package vn.valoria.land.geometry;

import org.bukkit.Location;

import java.util.List;

public sealed interface Geometry permits RectangleGeometry, PolygonGeometry {
    boolean contains(Location location);
    long calculateArea();
    boolean overlaps(Geometry other);
    String worldName();
}
