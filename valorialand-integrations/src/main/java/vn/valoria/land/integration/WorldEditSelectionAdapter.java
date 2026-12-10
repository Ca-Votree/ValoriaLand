package vn.valoria.land.integration;

import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector2;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.regions.Polygonal2DRegion;
import com.sk89q.worldedit.regions.Region;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Optional;

/**
 * Optional WorldEdit selection adapter supporting Cuboid and Polygonal2D regions (spec D-06).
 */
public final class WorldEditSelectionAdapter {
    public record Point(int x, int z) {}

    public record SelectionSnapshot(
            boolean polygon,
            String worldName,
            int minX, int maxX,
            int minY, int maxY,
            int minZ, int maxZ,
            List<Point> points
    ) {}

    public Optional<SelectionSnapshot> readSelection(Player player) {
        if (player == null) return Optional.empty();
        try {
            var session = WorldEdit.getInstance().getSessionManager().get(BukkitAdapter.adapt(player));
            Region region = session.getSelection(BukkitAdapter.adapt(player.getWorld()));
            if (region instanceof CuboidRegion cuboid) {
                var min = cuboid.getMinimumPoint();
                var max = cuboid.getMaximumPoint();
                return Optional.of(new SelectionSnapshot(
                        false, player.getWorld().getName(),
                        min.x(), max.x(), min.y(), max.y(), min.z(), max.z(), List.of()));
            }
            if (region instanceof Polygonal2DRegion poly) {
                List<Point> pts = toPoints(poly.getPoints());
                var min = poly.getMinimumPoint();
                var max = poly.getMaximumPoint();
                return Optional.of(new SelectionSnapshot(
                        true, player.getWorld().getName(),
                        min.x(), max.x(), poly.getMinimumY(), poly.getMaximumY(), min.z(), max.z(), pts));
            }
        } catch (IncompleteRegionException ignored) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    static List<Point> toPoints(List<BlockVector2> points) {
        return points.stream().map(point -> new Point(point.x(), point.z())).toList();
    }
}
