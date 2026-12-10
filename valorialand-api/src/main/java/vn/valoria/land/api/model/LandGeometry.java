package vn.valoria.land.api.model;

public interface LandGeometry {
    GeometryType getType();

    String getWorldName();

    int getMinY();

    int getMaxY();

    long getBlockArea();

    double getGeometricArea();

    boolean contains(int x, int z);

    default boolean contains(int x, int y, int z) {
        return y >= getMinY() && y <= getMaxY() && contains(x, z);
    }

    boolean intersects(LandGeometry other);

    BoundingBox2D getBounds();
}
