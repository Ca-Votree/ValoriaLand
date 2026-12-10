package vn.valoria.land.geometry;

import vn.valoria.land.api.model.BoundingBox2D;
import vn.valoria.land.api.model.GeometryType;
import vn.valoria.land.api.model.LandGeometry;

import java.util.List;
import java.util.Objects;

public record PolygonGeometry(
        String worldName,
        int minY,
        int maxY,
        List<Point> vertices,
        int maxVertices
) implements Geometry {
    public static final int DEFAULT_MAX_VERTICES = 64;

    public record Point(int x, int z) {}

    public PolygonGeometry(String worldName, int minY, int maxY, List<Point> vertices) {
        this(worldName, minY, maxY, vertices, DEFAULT_MAX_VERTICES);
    }

    public PolygonGeometry(String worldName, int minY, int maxY, List<Point> vertices, int maxVertices) {
        Objects.requireNonNull(worldName, "worldName");
        if (minY > maxY) throw new IllegalArgumentException("Invalid Y bounds");
        if (vertices == null || vertices.size() < 3) {
            throw new IllegalArgumentException("Polygon requires at least 3 vertices");
        }
        int allowedMax = Math.max(3, maxVertices);
        if (vertices.size() > allowedMax) {
            throw new IllegalArgumentException("Polygon exceeds max vertices limit (" + allowedMax + ")");
        }
        this.worldName = worldName;
        this.minY = minY;
        this.maxY = maxY;
        this.vertices = List.copyOf(vertices);
        this.maxVertices = allowedMax;
        if (hasZeroLengthEdges() || hasSelfIntersection() || getGeometricArea() <= 0.0) {
            throw new IllegalArgumentException("Invalid polygon: zero edge, zero area, or self-intersection");
        }
    }

    @Override
    public GeometryType getType() {
        return GeometryType.POLYGON;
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
    public BoundingBox2D getBounds() {
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Point p : vertices) {
            if (p.x() < minX) minX = p.x();
            if (p.x() > maxX) maxX = p.x();
            if (p.z() < minZ) minZ = p.z();
            if (p.z() > maxZ) maxZ = p.z();
        }
        return new BoundingBox2D(minX, maxX, minZ, maxZ);
    }

    @Override
    public boolean contains(int x, int z) {
        return containsDouble(x + 0.5, z + 0.5);
    }

    public boolean containsDouble(double px, double pz) {
        int n = vertices.size();
        for (int i = 0; i < n; i++) {
            Point a = vertices.get(i);
            Point b = vertices.get((i + 1) % n);
            if (pointOnSegment(px, pz, a.x(), a.z(), b.x(), b.z())) {
                return true;
            }
        }
        boolean inside = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            Point a = vertices.get(i);
            Point b = vertices.get(j);
            if ((a.z() > pz) != (b.z() > pz)
                    && px < (double) (b.x() - a.x()) * (pz - a.z()) / (double) (b.z() - a.z()) + a.x()) {
                inside = !inside;
            }
        }
        return inside;
    }

    @Override
    public long getBlockArea() {
        BoundingBox2D box = getBounds();
        long count = 0;
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                if (contains(x, z)) {
                    count++;
                }
            }
        }
        return count;
    }

    @Override
    public double getGeometricArea() {
        long twiceArea = 0;
        int n = vertices.size();
        for (int i = 0; i < n; i++) {
            Point a = vertices.get(i);
            Point b = vertices.get((i + 1) % n);
            twiceArea += (long) a.x() * b.z() - (long) b.x() * a.z();
        }
        return Math.abs(twiceArea) / 2.0;
    }

    @Override
    public long calculateArea() {
        return getBlockArea();
    }

    private boolean hasZeroLengthEdges() {
        for (int i = 0; i < vertices.size(); i++) {
            Point a = vertices.get(i);
            Point b = vertices.get((i + 1) % vertices.size());
            if (a.equals(b)) return true;
        }
        return false;
    }

    private boolean hasSelfIntersection() {
        int n = vertices.size();
        for (int i = 0; i < n; i++) {
            Point a = vertices.get(i);
            Point b = vertices.get((i + 1) % n);
            for (int j = i + 1; j < n; j++) {
                if (j == i + 1 || (i == 0 && j == n - 1)) continue;
                Point c = vertices.get(j);
                Point d = vertices.get((j + 1) % n);
                if (segmentsIntersectInclusive(a, b, c, d)) return true;
            }
        }
        return false;
    }

    @Override
    public boolean intersects(LandGeometry other) {
        if (other == null || !worldName.equals(other.getWorldName())) return false;
        if (minY > other.getMaxY() || maxY < other.getMinY()) return false;
        BoundingBox2D ownBox = getBounds();
        BoundingBox2D otherBox = other.getBounds();
        if (!ownBox.intersects(otherBox)) return false;

        int minX = Math.max(ownBox.minX(), otherBox.minX());
        int maxX = Math.min(ownBox.maxX(), otherBox.maxX());
        int minZ = Math.max(ownBox.minZ(), otherBox.minZ());
        int maxZ = Math.min(ownBox.maxZ(), otherBox.maxZ());
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (contains(x, z) && other.contains(x, z)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean pointOnSegment(double px, double pz, double ax, double az, double bx, double bz) {
        double cross = (px - ax) * (bz - az) - (pz - az) * (bx - ax);
        if (Math.abs(cross) > 1e-9) return false;
        return px >= Math.min(ax, bx) - 1e-9 && px <= Math.max(ax, bx) + 1e-9
                && pz >= Math.min(az, bz) - 1e-9 && pz <= Math.max(az, bz) + 1e-9;
    }

    private static boolean segmentsIntersectInclusive(Point a, Point b, Point c, Point d) {
        long abC = cross(a, b, c);
        long abD = cross(a, b, d);
        long cdA = cross(c, d, a);
        long cdB = cross(c, d, b);
        if (((abC > 0 && abD < 0) || (abC < 0 && abD > 0))
                && ((cdA > 0 && cdB < 0) || (cdA < 0 && cdB > 0))) {
            return true;
        }
        if (abC == 0 && onSegment(a, b, c)) return true;
        if (abD == 0 && onSegment(a, b, d)) return true;
        if (cdA == 0 && onSegment(c, d, a)) return true;
        return cdB == 0 && onSegment(c, d, b);
    }

    private static boolean onSegment(Point a, Point b, Point p) {
        return p.x() >= Math.min(a.x(), b.x()) && p.x() <= Math.max(a.x(), b.x())
                && p.z() >= Math.min(a.z(), b.z()) && p.z() <= Math.max(a.z(), b.z());
    }

    private static long cross(Point a, Point b, Point c) {
        return (long) (b.x() - a.x()) * (c.z() - a.z())
                - (long) (b.z() - a.z()) * (c.x() - a.x());
    }
}
