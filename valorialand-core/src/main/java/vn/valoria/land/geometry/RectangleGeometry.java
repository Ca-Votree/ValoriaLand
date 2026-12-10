package vn.valoria.land.geometry;

import vn.valoria.land.api.model.BoundingBox2D;
import vn.valoria.land.api.model.GeometryType;
import vn.valoria.land.api.model.LandGeometry;

import java.util.Objects;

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
        Objects.requireNonNull(worldName, "worldName");
        if (minX > maxX || minZ > maxZ || minY > maxY) {
            throw new IllegalArgumentException("Invalid rectangle bounds");
        }
    }

    @Override
    public GeometryType getType() {
        return GeometryType.RECTANGLE;
    }

    @Override
    public String getWorldName() {
        return worldName;
    }

    @Override
    public int getMinY() {
        return minY;
    }

    @Override
    public int getMaxY() {
        return maxY;
    }

    @Override
    public long getBlockArea() {
        return (long) (maxX - minX + 1) * (maxZ - minZ + 1);
    }

    @Override
    public double getGeometricArea() {
        return (double) getBlockArea();
    }

    @Override
    public boolean contains(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    @Override
    public BoundingBox2D getBounds() {
        return new BoundingBox2D(minX, maxX, minZ, maxZ);
    }

    @Override
    public boolean intersects(LandGeometry other) {
        if (other == null || !worldName.equals(other.getWorldName())) return false;
        if (minY > other.getMaxY() || maxY < other.getMinY()) return false;
        BoundingBox2D otherBounds = other.getBounds();
        if (!getBounds().intersects(otherBounds)) return false;
        if (other instanceof RectangleGeometry) return true;
        return other.intersects(this);
    }
}
