package vn.valoria.land.api.model;

import java.util.Objects;

public record Location3D(
        String worldName,
        double x,
        double y,
        double z,
        float yaw,
        float pitch
) {
    public Location3D {
        Objects.requireNonNull(worldName, "worldName");
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException("Location coordinates must be finite");
        }
    }
}
