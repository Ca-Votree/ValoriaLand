package vn.valoria.land.api.model;

import java.util.Objects;

public record BlockPosition(String worldName, int x, int y, int z) {
    public BlockPosition {
        Objects.requireNonNull(worldName, "worldName");
    }
}
