package vn.valoria.land.database;

/** Persistent association between a land and its exclusively managed WorldGuard region. */
public record WorldGuardRegionMapping(
        String landId, String worldName, String regionId, State state, String expectedFingerprint) {
    public enum State {
        PENDING,
        ACTIVE
    }
}
