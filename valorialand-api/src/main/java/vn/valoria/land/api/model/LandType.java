package vn.valoria.land.api.model;

import java.util.Objects;

/** Immutable land type defaults used by pricing and presentation. */
public record LandType(String id, String displayName, Money rentalPrice, Money salePrice) {
    public LandType {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(rentalPrice, "rentalPrice");
        Objects.requireNonNull(salePrice, "salePrice");
        if (!id.matches("[a-z0-9_-]{3,64}")) {
            throw new IllegalArgumentException("Invalid land type id");
        }
    }
}
