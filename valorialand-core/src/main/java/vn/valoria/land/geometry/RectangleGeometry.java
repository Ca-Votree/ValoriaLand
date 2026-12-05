package vn.valoria.land.geometry;

import org.bukkit.Location;

public record RectangleGeometry(
        String worldName,
        int minX,
        int maxX,
        int minY,
        int maxY,
        int minZ,
        int maxZ
) implements Geometry {
    public RectangleGeometry {
        if (minX > maxX || minZ > maxZ || minY > maxY) {
            throw new IllegalArgumentException("Invalid rectangle bounds");
        }
    }

    @Override
    public boolean contains(Location location) {
        if (!worldName.equals(location.getWorld().getName())) return false;
        int x = location.getBlockX();
        int y = location.getBlockY();
        int z = location.getBlockZ();
        return x >= minX && x <= maxX && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }

    @Override
    public long calculateArea() {
        return (long) (maxX - minX + 1) * (maxZ - minZ + 1);
    }

    @Override
    public boolean overlaps(Geometry other) {
        if (!worldName.equals(other.worldName())) return false;
        if (other instanceof RectangleGeometry r) {
            return minX <= r.maxX && maxX >= r.minX
                    && minY <= r.maxY && maxY >= r.minY
                    && minZ <= r.maxZ && maxZ >= r.minZ;
        }
        if (other instanceof PolygonGeometry p) {
            return p.overlaps(this);
        }
        return false;
    }
}
