package vn.valoria.land.api.model;

import java.util.Locale;

public enum BlockRuleAction {
    BREAK,
    PLACE,
    INTERACT,
    CONTAINER,
    BUCKET,
    FERTILIZE,
    TRAMPLE,
    EXPLODE,
    FIRE,
    PISTON,
    FLUID_FLOW,
    GROW,
    PHYSICS,
    USE,
    PLACE_ITEM,
    HOLD_BREAK;

    public String configKey() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    public static BlockRuleAction fromConfigKey(String key) {
        if (key == null) throw new IllegalArgumentException("Action key is null");
        String normalized = key.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return BlockRuleAction.valueOf(normalized);
    }
}
