package vn.valoria.land.api.model;

public class IllegalStateTransitionException extends IllegalStateException {
    private final LandStatus fromStatus;
    private final LockPhase fromPhase;
    private final LandStatus toStatus;
    private final LockPhase toPhase;

    public IllegalStateTransitionException(
            LandStatus fromStatus, LockPhase fromPhase,
            LandStatus toStatus, LockPhase toPhase, String message) {
        super(message);
        this.fromStatus = fromStatus;
        this.fromPhase = fromPhase;
        this.toStatus = toStatus;
        this.toPhase = toPhase;
    }

    public LandStatus fromStatus() { return fromStatus; }
    public LockPhase fromPhase() { return fromPhase; }
    public LandStatus toStatus() { return toStatus; }
    public LockPhase toPhase() { return toPhase; }
}
