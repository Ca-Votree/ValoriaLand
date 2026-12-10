package vn.valoria.land.integration;

import com.sk89q.worldedit.math.BlockVector2;
import org.junit.jupiter.api.Test;
import vn.valoria.land.geometry.PolygonGeometry;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorldEditSelectionAdapterTest {
    @Test
    void polygonSelectionMatchesNativeGeometry() {
        List<PolygonGeometry.Point> nativePoints = List.of(
                new PolygonGeometry.Point(2, 3),
                new PolygonGeometry.Point(8, 3),
                new PolygonGeometry.Point(8, 9),
                new PolygonGeometry.Point(2, 9));
        List<WorldEditSelectionAdapter.Point> adaptedPoints = WorldEditSelectionAdapter.toPoints(List.of(
                BlockVector2.at(2, 3),
                BlockVector2.at(8, 3),
                BlockVector2.at(8, 9),
                BlockVector2.at(2, 9)));

        PolygonGeometry nativeGeometry = new PolygonGeometry("world", 0, 255, nativePoints);
        PolygonGeometry adaptedGeometry = new PolygonGeometry(
                "world",
                0,
                255,
                adaptedPoints.stream().map(point -> new PolygonGeometry.Point(point.x(), point.z())).toList());

        assertEquals(nativeGeometry, adaptedGeometry);
    }
}
