package vn.valoria.land.api.model;

import java.util.Objects;

/**
 * Enforces valid Land status and lock-phase transitions according to ValoriaLand V2.1 spec section 4.1.
 */
public final class LandStateMachine {
    private LandStateMachine() {
    }

    public static boolean canTransition(
            LandStatus fromStatus, LockPhase fromPhase,
            LandStatus toStatus, LockPhase toPhase) {
        Objects.requireNonNull(fromStatus, "fromStatus");
        Objects.requireNonNull(fromPhase, "fromPhase");
        Objects.requireNonNull(toStatus, "toStatus");
        Objects.requireNonNull(toPhase, "toPhase");

        if (toStatus == LandStatus.EXPIRED_LOCKED && toPhase == LockPhase.NONE) {
            return false;
        }
        if (toStatus != LandStatus.EXPIRED_LOCKED && toPhase != LockPhase.NONE) {
            return false;
        }
        if (fromStatus == LandStatus.EXPIRED_LOCKED && fromPhase == LockPhase.NONE) {
            return false;
        }
        if (fromStatus != LandStatus.EXPIRED_LOCKED && fromPhase != LockPhase.NONE) {
            return false;
        }

        // Any status can enter MAINTENANCE or DISABLED, and exiting them restores the prior status.
        if (toStatus == LandStatus.MAINTENANCE || toStatus == LandStatus.DISABLED) {
            return true;
        }
        if (fromStatus == LandStatus.MAINTENANCE || fromStatus == LandStatus.DISABLED) {
            return toStatus != LandStatus.MAINTENANCE && toStatus != LandStatus.DISABLED;
        }

        if (fromStatus == LandStatus.AVAILABLE) {
            return toStatus == LandStatus.RENTED || toStatus == LandStatus.OWNED;
        }
        if (fromStatus == LandStatus.RENTED) {
            return (toStatus == LandStatus.EXPIRED_LOCKED && toPhase == LockPhase.GRACE)
                    || (toStatus == LandStatus.AVAILABLE && toPhase == LockPhase.NONE);
        }
        if (fromStatus == LandStatus.OWNED) {
            return toStatus == LandStatus.AVAILABLE && toPhase == LockPhase.NONE;
        }
        if (fromStatus == LandStatus.EXPIRED_LOCKED) {
            if (fromPhase == LockPhase.GRACE) {
                return (toStatus == LandStatus.RENTED && toPhase == LockPhase.NONE)
                        || (toStatus == LandStatus.EXPIRED_LOCKED && toPhase == LockPhase.LOCKED);
            }
            if (fromPhase == LockPhase.LOCKED) {
                return (toStatus == LandStatus.RENTED && toPhase == LockPhase.NONE)
                        || (toStatus == LandStatus.AVAILABLE && toPhase == LockPhase.NONE);
            }
        }
        return false;
    }

    public static void requireTransition(
            LandStatus fromStatus, LockPhase fromPhase,
            LandStatus toStatus, LockPhase toPhase) {
        if (!canTransition(fromStatus, fromPhase, toStatus, toPhase)) {
            throw new IllegalStateTransitionException(
                    fromStatus, fromPhase, toStatus, toPhase,
                    "Invalid land state transition: " + fromStatus + "(" + fromPhase + ") -> "
                            + toStatus + "(" + toPhase + ")");
        }
    }
}
