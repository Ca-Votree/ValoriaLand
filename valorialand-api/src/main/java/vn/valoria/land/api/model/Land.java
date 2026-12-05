package vn.valoria.land.api.model;

import java.util.Objects;
import java.util.UUID;

public record Land(
        String id,
        String name,
        String type,
        LandStatus status,
        UUID worldId,
        String worldName,
        long area,
        double rentalPrice,
        double salePrice
) {
    public Land {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
    }
}
