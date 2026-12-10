package vn.valoria.land.api.model;

import java.util.Map;
import java.util.Objects;

public record ItemSnapshot(String materialId, Map<String, String> customData, int customModelData) {
    public ItemSnapshot {
        Objects.requireNonNull(materialId, "materialId");
        customData = customData == null ? Map.of() : Map.copyOf(customData);
    }
}
