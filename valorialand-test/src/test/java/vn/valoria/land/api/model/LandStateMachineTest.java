package vn.valoria.land.api.model;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LandStateMachineTest {
    private record State(LandStatus status, LockPhase phase) {}
    private record Edge(State from, State to) {}

    private static State state(LandStatus status, LockPhase phase) {
        return new State(status, phase);
    }

    @Test
    void acceptsEveryTransitionInTheStateTable() {
        State available = state(LandStatus.AVAILABLE, LockPhase.NONE);
        State rented = state(LandStatus.RENTED, LockPhase.NONE);
        State owned = state(LandStatus.OWNED, LockPhase.NONE);
        State grace = state(LandStatus.EXPIRED_LOCKED, LockPhase.GRACE);
        State locked = state(LandStatus.EXPIRED_LOCKED, LockPhase.LOCKED);
        Set<Edge> listed = Set.of(
                new Edge(available, rented), new Edge(available, owned),
                new Edge(rented, grace), new Edge(grace, rented), new Edge(grace, locked),
                new Edge(locked, rented), new Edge(locked, available),
                new Edge(rented, available), new Edge(owned, available));

        for (Edge edge : listed) {
            assertTrue(LandStateMachine.canTransition(edge.from().status(), edge.from().phase(),
                    edge.to().status(), edge.to().phase()), edge.toString());
            assertDoesNotThrow(() -> LandStateMachine.requireTransition(edge.from().status(), edge.from().phase(),
                    edge.to().status(), edge.to().phase()), edge.toString());
        }
        for (LandStatus from : LandStatus.values()) {
            for (LockPhase fromPhase : LockPhase.values()) {
                State source = state(from, fromPhase);
                for (LandStatus to : LandStatus.values()) {
                    for (LockPhase toPhase : LockPhase.values()) {
                        State target = state(to, toPhase);
                        boolean validSource = from == LandStatus.EXPIRED_LOCKED
                                ? fromPhase != LockPhase.NONE : fromPhase == LockPhase.NONE;
                        boolean validTarget = to == LandStatus.EXPIRED_LOCKED
                                ? toPhase != LockPhase.NONE : toPhase == LockPhase.NONE;
                        boolean temporaryOverride = to == LandStatus.MAINTENANCE || to == LandStatus.DISABLED;
                        boolean temporaryRestore = from == LandStatus.MAINTENANCE || from == LandStatus.DISABLED;
                        boolean expected = validSource && validTarget && (temporaryOverride
                                || temporaryRestore || listed.contains(new Edge(source, target)));
                        boolean actual = LandStateMachine.canTransition(from, fromPhase, to, toPhase);
                        assertTrue(expected == actual, source + " -> " + target);
                        if (expected) {
                            assertDoesNotThrow(() -> LandStateMachine.requireTransition(from, fromPhase,
                                    to, toPhase), source + " -> " + target);
                        } else {
                            assertThrows(IllegalStateTransitionException.class,
                                    () -> LandStateMachine.requireTransition(from, fromPhase, to, toPhase),
                                    source + " -> " + target);
                        }
                    }
                }
            }
        }
    }

    @Test
    void maintenanceAndDisabledCanTemporarilyOverrideAnyValidState() {
        for (LandStatus from : LandStatus.values()) {
            LockPhase phase = from == LandStatus.EXPIRED_LOCKED ? LockPhase.GRACE : LockPhase.NONE;
            for (LandStatus temporary : Set.of(LandStatus.MAINTENANCE, LandStatus.DISABLED)) {
                assertTrue(LandStateMachine.canTransition(from, phase, temporary, LockPhase.NONE));
            }
        }
    }

    @Test
    void rejectsInvalidSourceAndTargetLockPhases() {
        assertFalse(LandStateMachine.canTransition(LandStatus.AVAILABLE, LockPhase.GRACE,
                LandStatus.RENTED, LockPhase.NONE));
        assertFalse(LandStateMachine.canTransition(LandStatus.EXPIRED_LOCKED, LockPhase.NONE,
                LandStatus.RENTED, LockPhase.NONE));
        assertFalse(LandStateMachine.canTransition(LandStatus.RENTED, LockPhase.NONE,
                LandStatus.EXPIRED_LOCKED, LockPhase.NONE));
        assertFalse(LandStateMachine.canTransition(LandStatus.AVAILABLE, LockPhase.NONE,
                LandStatus.OWNED, LockPhase.LOCKED));
    }
}
