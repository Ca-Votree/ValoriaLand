package vn.valoria.land.geometry;

import com.sk89q.worldguard.protection.regions.ProtectedCuboidRegion;
import com.sk89q.worldedit.math.BlockVector3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RectangleWorldGuardConformanceTest {
    @Test
    void rectangleContainsMatchesWorldGuardAcrossItsBoundingBox() {
        RectangleGeometry geometry = new RectangleGeometry("world", -19, 22, -12, 41, -7, 18);
        ProtectedCuboidRegion region = new ProtectedCuboidRegion("test_land",
                BlockVector3.at(-19, -12, -7), BlockVector3.at(22, 41, 18));

        for (int x = -20; x <= 23; x++) {
            for (int y = -13; y <= 42; y++) {
                for (int z = -8; z <= 19; z++) {
                    assertEquals(region.contains(x, y, z), geometry.contains(x, y, z),
                            "Containment differs at " + x + "," + y + "," + z);
                }
            }
        }
    }
}
