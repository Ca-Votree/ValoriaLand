package vn.valoria.land.command;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConfirmationRegistryTest {
    @Test
    void confirmationRunsOnceAndCannotBeReplayed() {
        ConfirmationRegistry registry = new ConfirmationRegistry(() -> 10L, 30L);
        AtomicInteger executions = new AtomicInteger();
        registry.request("admin", executions::incrementAndGet);

        assertEquals(ConfirmationRegistry.Result.CONFIRMED, registry.confirm("admin"));
        assertEquals(ConfirmationRegistry.Result.MISSING, registry.confirm("admin"));
        assertEquals(1, executions.get());
    }

    @Test
    void expiredConfirmationDoesNotRunItsAction() {
        AtomicLong clock = new AtomicLong(10L);
        ConfirmationRegistry registry = new ConfirmationRegistry(clock::get, 30L);
        AtomicInteger executions = new AtomicInteger();
        registry.request("admin", executions::incrementAndGet);
        clock.set(41L);

        assertEquals(ConfirmationRegistry.Result.EXPIRED, registry.confirm("admin"));
        assertEquals(0, executions.get());
    }
}