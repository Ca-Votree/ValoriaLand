package vn.valoria.land.api.model;

public enum LandPermission {
    BUILD,
    BREAK,
    PLACE,
    INTERACT,
    CONTAINER,
    DOOR,
    REDSTONE,
    ENTITY,
    PVP,
    EXPLOSION,
    EXPLOSIONS,
    FIRE,
    PISTON,
    FLUID,
    GROW,
    BUCKET,
    TRAMPLE;

    public LandPermission canonical() {
        return this == EXPLOSIONS ? EXPLOSION : this;
    }
}
