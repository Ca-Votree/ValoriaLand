package vn.valoria.land.geometry;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GeometryTest {
    @Test
    void rectangleCalculatesAreaAndRejectsInvertedBounds() {
        RectangleGeometry rectangle = new RectangleGeometry("world", 0, 9, 60, 120, 0, 9);
        assertEquals(100, rectangle.calculateArea());
        assertThrows(IllegalArgumentException.class,
                () -> new RectangleGeometry("world", 10, 9, 60, 120, 0, 9));
    }

    @Test
    void rectangleOverlapRespectsWorldAndVerticalBounds() {
        RectangleGeometry first = new RectangleGeometry("world", 0, 9, 60, 70, 0, 9);
        assertTrue(first.overlaps(new RectangleGeometry("world", 5, 15, 70, 80, 5, 15)));
        assertFalse(first.overlaps(new RectangleGeometry("world", 5, 15, 71, 80, 5, 15)));
        assertFalse(first.overlaps(new RectangleGeometry("nether", 5, 15, 60, 70, 5, 15)));
    }

    @Test
    void polygonCalculatesShoelaceArea() {
        PolygonGeometry polygon = new PolygonGeometry("world", 60, 120, List.of(
                new PolygonGeometry.Point(0, 0),
                new PolygonGeometry.Point(10, 0),
                new PolygonGeometry.Point(10, 10),
                new PolygonGeometry.Point(0, 10)));
        assertEquals(100, polygon.calculateArea());
    }

    @Test
    void polygonRejectsZeroLengthAndMissingVertices() {
        assertThrows(IllegalArgumentException.class,
                () -> new PolygonGeometry("world", 60, 120, List.of(
                        new PolygonGeometry.Point(0, 0),
                        new PolygonGeometry.Point(0, 0),
                        new PolygonGeometry.Point(10, 10))));
        assertThrows(IllegalArgumentException.class,
                () -> new PolygonGeometry("world", 60, 120, List.of(
                        new PolygonGeometry.Point(0, 0),
                        new PolygonGeometry.Point(10, 10))));
    }

    @Test
    void polygonRejectsSelfIntersection() {
        assertThrows(IllegalArgumentException.class,
                () -> new PolygonGeometry("world", 60, 120, List.of(
                        new PolygonGeometry.Point(0, 0),
                        new PolygonGeometry.Point(10, 10),
                        new PolygonGeometry.Point(0, 10),
                        new PolygonGeometry.Point(10, 0))));
    }
}
