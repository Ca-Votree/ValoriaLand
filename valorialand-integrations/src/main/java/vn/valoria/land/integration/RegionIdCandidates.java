package vn.valoria.land.integration;

import vn.valoria.land.api.model.LandIdValidator;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Deterministic collision candidates; persisted mappings remain the source of truth once reserved. */
public final class RegionIdCandidates {
    private RegionIdCandidates() {
    }

    public static List<String> forLand(String landId) {
        String id = LandIdValidator.normalize(landId);
        String base = "valoria_land_" + id.replace('-', '_');
        return List.of(base, base + "_" + suffix(id));
    }

    private static String suffix(String id) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(id.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }
}
