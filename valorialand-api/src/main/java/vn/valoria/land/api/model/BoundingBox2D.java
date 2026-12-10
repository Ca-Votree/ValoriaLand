package vn.valoria.land.api.model;

public record BoundingBox2D(int minX, int maxX, int minZ, int maxZ) {
    public BoundingBox2D {
        if (minX > maxX || minZ > maxZ) {
            throw new IllegalArgumentException("Invalid bounding box bounds");
        }
    }

    public boolean contains(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public boolean intersects(BoundingBox2D other) {
        return minX <= other.maxX && maxX >= other.minX
                && minZ <= other.maxZ && maxZ >= other.minZ;
    }

    public long area() {
        return (long) (maxX - minX + 1) * (maxZ - minZ + 1);
    }
}
