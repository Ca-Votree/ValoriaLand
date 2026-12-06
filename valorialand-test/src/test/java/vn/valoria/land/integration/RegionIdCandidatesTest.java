package vn.valoria.land.integration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionIdCandidatesTest {
    @Test
    void producesDeterministicBoundedCandidatesForValidLandIds() {
        var candidates = RegionIdCandidates.forLand("plot-1");

        assertEquals(candidates, RegionIdCandidates.forLand("plot-1"));
        assertEquals(2, candidates.size());
        candidates.forEach(candidate -> {
            assertTrue(candidate.matches("[a-z0-9_]{3,63}"));
            assertTrue(candidate.length() <= 63);
        });
        assertNotEquals(RegionIdCandidates.forLand("plot-1").get(1),
                RegionIdCandidates.forLand("plot_1").get(1));
    }

    @Test
    void rejectsInvalidLandIds() {
        assertThrows(IllegalArgumentException.class, () -> RegionIdCandidates.forLand("bad id"));
    }
}
