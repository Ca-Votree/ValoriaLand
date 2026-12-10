package vn.valoria.land.service;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;
import vn.valoria.land.api.model.BoundingBox2D;
import vn.valoria.land.api.model.LandGeometry;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.geometry.PolygonGeometry;
import vn.valoria.land.geometry.RectangleGeometry;
import vn.valoria.land.integration.WorldEditSelectionAdapter;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages Native Selection (rectangle + polygon) and optional WorldEdit Selection Adapter, plus particle previews.
 */
public final class SelectionManager {
    public record ValidationResult(boolean valid, String messageKey, Map<String, String> placeholders, LandGeometry geometry) {}

    private final ConfigManager configManager;
    private final WorldEditSelectionAdapter worldEditAdapter;
    private final Map<UUID, Location> pos1 = new ConcurrentHashMap<>();
    private final Map<UUID, Location> pos2 = new ConcurrentHashMap<>();
    private final Map<UUID, List<Location>> polygonPoints = new ConcurrentHashMap<>();
    private final Map<UUID, LandGeometry> finishedSelections = new ConcurrentHashMap<>();

    public SelectionManager(ConfigManager configManager, boolean worldEditEnabled) {
        this.configManager = configManager;
        this.worldEditAdapter = worldEditEnabled ? new WorldEditSelectionAdapter() : null;
    }

    public void setPos1(Player player, Location loc) {
        polygonPoints.remove(player.getUniqueId());
        finishedSelections.remove(player.getUniqueId());
        pos1.put(player.getUniqueId(), loc.getBlock().getLocation());
    }

    public void setPos2(Player player, Location loc) {
        polygonPoints.remove(player.getUniqueId());
        finishedSelections.remove(player.getUniqueId());
        pos2.put(player.getUniqueId(), loc.getBlock().getLocation());
    }

    public int addPolygonPoint(Player player, Location loc) {
        pos1.remove(player.getUniqueId());
        pos2.remove(player.getUniqueId());
        finishedSelections.remove(player.getUniqueId());
        List<Location> list = polygonPoints.computeIfAbsent(player.getUniqueId(), ignored -> new ArrayList<>());
        list.add(loc.getBlock().getLocation());
        return list.size();
    }

    public void cancel(Player player) {
        pos1.remove(player.getUniqueId());
        pos2.remove(player.getUniqueId());
        polygonPoints.remove(player.getUniqueId());
        finishedSelections.remove(player.getUniqueId());
    }

    public ValidationResult finishAndResolve(Player player) {
        UUID pid = player.getUniqueId();
        LandGeometry geometry = finishedSelections.get(pid);
        if (geometry != null) {
            return validateGeometry(geometry);
        }
        List<Location> pts = polygonPoints.get(pid);
        if (pts != null && !pts.isEmpty()) {
            if (pts.size() < 3) {
                return new ValidationResult(false, "admin.selection_invalid",
                        Map.of("reason", "Polygon needs at least 3 points"), null);
            }
            World world = pts.get(0).getWorld();
            for (Location l : pts) {
                if (!Objects.equals(l.getWorld(), world)) {
                    return new ValidationResult(false, "admin.corners_different_worlds", Map.of(), null);
                }
            }
            int minY = configManager.defaultFullHeight() ? world.getMinHeight() : configManager.defaultMinY();
            int maxY = configManager.defaultFullHeight() ? world.getMaxHeight() - 1 : configManager.defaultMaxY();
            List<PolygonGeometry.Point> polyPts = pts.stream()
                    .map(l -> new PolygonGeometry.Point(l.getBlockX(), l.getBlockZ()))
                    .toList();
            try {
                geometry = new PolygonGeometry(world.getName(), minY, maxY, polyPts, configManager.maxVertices());
                ValidationResult res = validateGeometry(geometry);
                if (res.valid()) finishedSelections.put(pid, geometry);
                return res;
            } catch (IllegalArgumentException e) {
                return new ValidationResult(false, "admin.selection_invalid", Map.of("reason", e.getMessage()), null);
            }
        }

        Location l1 = pos1.get(pid);
        Location l2 = pos2.get(pid);
        if (l1 != null && l2 != null) {
            if (!Objects.equals(l1.getWorld(), l2.getWorld())) {
                return new ValidationResult(false, "admin.corners_different_worlds", Map.of(), null);
            }
            World world = l1.getWorld();
            int minY = configManager.defaultFullHeight() ? world.getMinHeight() : Math.min(l1.getBlockY(), l2.getBlockY());
            int maxY = configManager.defaultFullHeight() ? world.getMaxHeight() - 1 : Math.max(l1.getBlockY(), l2.getBlockY());
            geometry = new RectangleGeometry(world.getName(),
                    Math.min(l1.getBlockX(), l2.getBlockX()), Math.max(l1.getBlockX(), l2.getBlockX()),
                    minY, maxY,
                    Math.min(l1.getBlockZ(), l2.getBlockZ()), Math.max(l1.getBlockZ(), l2.getBlockZ()));
            ValidationResult res = validateGeometry(geometry);
            if (res.valid()) finishedSelections.put(pid, geometry);
            return res;
        }

        // Optional WorldEdit fallback
        if (worldEditAdapter != null && configManager.worldEditSelectionEnabled()) {
            Optional<WorldEditSelectionAdapter.SelectionSnapshot> we = worldEditAdapter.readSelection(player);
            if (we.isPresent()) {
                var s = we.get();
                World world = Bukkit.getWorld(s.worldName());
                int minY = configManager.defaultFullHeight() && world != null ? world.getMinHeight() : s.minY();
                int maxY = configManager.defaultFullHeight() && world != null ? world.getMaxHeight() - 1 : s.maxY();
                try {
                    if (s.polygon()) {
                        List<PolygonGeometry.Point> polyPts = s.points().stream()
                                .map(p -> new PolygonGeometry.Point(p.x(), p.z())).toList();
                        geometry = new PolygonGeometry(s.worldName(), minY, maxY, polyPts, configManager.maxVertices());
                    } else {
                        geometry = new RectangleGeometry(s.worldName(), s.minX(), s.maxX(), minY, maxY, s.minZ(), s.maxZ());
                    }
                    return validateGeometry(geometry);
                } catch (IllegalArgumentException e) {
                    return new ValidationResult(false, "admin.selection_invalid", Map.of("reason", e.getMessage()), null);
                }
            }
        }

        return new ValidationResult(false, "admin.select_corners", Map.of(), null);
    }

    private ValidationResult validateGeometry(LandGeometry geometry) {
        long area = geometry.getBlockArea();
        long min = configManager.minArea();
        long max = configManager.maxArea();
        if (area < min || area > max) {
            return new ValidationResult(false, "admin.area_out_of_range",
                    Map.of("min", Long.toString(min), "max", Long.toString(max)), null);
        }
        if (configManager.worldBorderCheck()) {
            World world = Bukkit.getWorld(geometry.getWorldName());
            if (world != null) {
                WorldBorder border = world.getWorldBorder();
                BoundingBox2D bounds = geometry.getBounds();
                Location c1 = new Location(world, bounds.minX() + 0.5, 64, bounds.minZ() + 0.5);
                Location c2 = new Location(world, bounds.maxX() + 0.5, 64, bounds.maxZ() + 0.5);
                if (!border.isInside(c1) || !border.isInside(c2)) {
                    return new ValidationResult(false, "admin.outside_world_border", Map.of(), null);
                }
            }
        }
        return new ValidationResult(true, "admin.selection_finished",
                Map.of("shape", geometry.getType().name(), "area", Long.toString(area)), geometry);
    }

    public void showBorder(Player player, LandGeometry geometry) {
        World world = Bukkit.getWorld(geometry.getWorldName());
        if (world == null) return;
        double y = Math.min(Math.max(player.getLocation().getY() + 1.0, geometry.getMinY()), geometry.getMaxY());
        if (geometry instanceof RectangleGeometry r) {
            for (int x = r.minX(); x <= r.maxX(); x += Math.max(1, (r.maxX() - r.minX()) / 32)) {
                player.spawnParticle(Particle.HAPPY_VILLAGER, x + 0.5, y, r.minZ() + 0.5, 1, 0, 0, 0, 0);
                player.spawnParticle(Particle.HAPPY_VILLAGER, x + 0.5, y, r.maxZ() + 0.5, 1, 0, 0, 0, 0);
            }
            for (int z = r.minZ(); z <= r.maxZ(); z += Math.max(1, (r.maxZ() - r.minZ()) / 32)) {
                player.spawnParticle(Particle.HAPPY_VILLAGER, r.minX() + 0.5, y, z + 0.5, 1, 0, 0, 0, 0);
                player.spawnParticle(Particle.HAPPY_VILLAGER, r.maxX() + 0.5, y, z + 0.5, 1, 0, 0, 0, 0);
            }
        } else if (geometry instanceof PolygonGeometry p) {
            List<PolygonGeometry.Point> pts = p.vertices();
            for (int i = 0; i < pts.size(); i++) {
                PolygonGeometry.Point a = pts.get(i);
                PolygonGeometry.Point b = pts.get((i + 1) % pts.size());
                int steps = Math.max(1, Math.min(32, Math.max(Math.abs(b.x() - a.x()), Math.abs(b.z() - a.z()))));
                for (int s = 0; s <= steps; s++) {
                    double t = (double) s / steps;
                    double px = a.x() + (b.x() - a.x()) * t + 0.5;
                    double pz = a.z() + (b.z() - a.z()) * t + 0.5;
                    player.spawnParticle(Particle.HAPPY_VILLAGER, px, y, pz, 1, 0, 0, 0, 0);
                }
            }
        }
    }
}
