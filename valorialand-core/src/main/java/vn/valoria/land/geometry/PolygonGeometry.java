package vn.valoria.land.geometry;

import org.bukkit.Location;

import java.util.ArrayList;
import java.util.List;

public record PolygonGeometry(
        String worldName,
        int minY,
        int maxY,
        List<Point> vertices
) implements Geometry {
    public record Point(int x, int z) {}

    public PolygonGeometry(String worldName, int minY, int maxY, List<Point> vertices) {
        if (minY > maxY) throw new IllegalArgumentException("Invalid Y bounds");
        if (vertices == null || vertices.size() < 3) throw new IllegalArgumentException("Polygon requires at least 3 vertices");
        this.worldName = worldName;
        this.minY = minY;
        this.maxY = maxY;
        this.vertices = List.copyOf(vertices);
        if (hasZeroLengthEdges() || hasSelfIntersection()) {
            throw new IllegalArgumentException("Invalid polygon: zero edge or self-intersection");
        }
    }

    @Override
    public boolean contains(Location location) {
        if (location.getWorld() == null || !worldName.equals(location.getWorld().getName())) return false;
        int y = location.getBlockY();
        if (y < minY || y > maxY) return false;
        int x = location.getBlockX();
        int z = location.getBlockZ();
        boolean inside = false;
        for (int i = 0, j = vertices.size() - 1; i < vertices.size(); j = i++) {
            Point a = vertices.get(i);
            Point b = vertices.get(j);
            if ((a.z() > z) != (b.z() > z)
                    && x < (double) (b.x() - a.x()) * (z - a.z()) / (b.z() - a.z()) + a.x()) {
                inside = !inside;
            }
        }
        return inside;
    }

    @Override
    public long calculateArea() {
        long twiceArea = 0;
        for (int i = 0; i < vertices.size(); i++) {
            Point a = vertices.get(i);
            Point b = vertices.get((i + 1) % vertices.size());
            twiceArea += (long) a.x() * b.z() - (long) b.x() * a.z();
        }
        return Math.abs(twiceArea) / 2;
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
                if (segmentsIntersect(a, b, c, d)) return true;
            }
        }
        return false;
    }

    @Override
    public boolean overlaps(Geometry other) {
        if (!worldName.equals(other.worldName())) return false;
        if (other instanceof RectangleGeometry r) {
            for (Point vertex : vertices) {
                if (vertex.x() >= r.minX() && vertex.x() <= r.maxX()
                        && vertex.z() >= r.minZ() && vertex.z() <= r.maxZ()) return true;
            }
            for (int x = r.minX(); x <= r.maxX(); x++) {
                if (contains(new Location(org.bukkit.Bukkit.getWorld(worldName), x, minY, r.minZ()))) return true;
                if (contains(new Location(org.bukkit.Bukkit.getWorld(worldName), x, minY, r.maxZ()))) return true;
            }
            return false;
        }
        if (other instanceof PolygonGeometry p) {
            for (Point vertex : vertices) {
                if (p.containsPoint(vertex)) return true;
            }
            for (Point vertex : p.vertices()) {
                if (containsPoint(vertex)) return true;
            }
            for (int i = 0; i < vertices.size(); i++) {
                Point a = vertices.get(i);
                Point b = vertices.get((i + 1) % vertices.size());
                for (int j = 0; j < p.vertices.size(); j++) {
                    Point c = p.vertices.get(j);
                    Point d = p.vertices.get((j + 1) % p.vertices.size());
                    if (segmentsIntersect(a, b, c, d)) return true;
                }
            }
        }
        return false;
    }

    private boolean containsPoint(Point point) {
        boolean inside = false;
        for (int i = 0, j = vertices.size() - 1; i < vertices.size(); j = i++) {
            Point a = vertices.get(i);
            Point b = vertices.get(j);
            if ((a.z() > point.z()) != (b.z() > point.z())
                    && point.x() < (double) (b.x() - a.x()) * (point.z() - a.z()) / (b.z() - a.z()) + a.x()) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static boolean segmentsIntersect(Point a, Point b, Point c, Point d) {
        long abC = cross(a, b, c);
        long abD = cross(a, b, d);
        long cdA = cross(c, d, a);
        long cdB = cross(c, d, b);
        return ((abC > 0 && abD < 0) || (abC < 0 && abD > 0))
                && ((cdA > 0 && cdB < 0) || (cdA < 0 && cdB > 0));
    }

    private static long cross(Point a, Point b, Point c) {
        return (long) (b.x() - a.x()) * (c.z() - a.z())
                - (long) (b.z() - a.z()) * (c.x() - a.x());
    }
}
