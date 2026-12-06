package vn.valoria.land.command;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

final class ConfirmationRegistry {
    private static final long DEFAULT_TIMEOUT_NANOS = 30_000_000_000L;

    enum Result {
        CONFIRMED,
        MISSING,
        EXPIRED
    }

    private final Map<String, PendingConfirmation> pending = new ConcurrentHashMap<>();
    private final LongSupplier nanoTime;
    private final long timeoutNanos;

    ConfirmationRegistry() {
        this(System::nanoTime, DEFAULT_TIMEOUT_NANOS);
    }

    ConfirmationRegistry(LongSupplier nanoTime, long timeoutNanos) {
        if (timeoutNanos <= 0) {
            throw new IllegalArgumentException("Confirmation timeout must be positive");
        }
        this.nanoTime = nanoTime;
        this.timeoutNanos = timeoutNanos;
    }

    void request(String sender, Runnable action) {
        long now = nanoTime.getAsLong();
        pending.entrySet().removeIf(entry -> expired(now, entry.getValue().expiresAtNanos()));
        pending.put(sender, new PendingConfirmation(now + timeoutNanos, action));
    }

    Result confirm(String sender) {
        PendingConfirmation confirmation = pending.remove(sender);
        if (confirmation == null) {
            return Result.MISSING;
        }
        if (expired(nanoTime.getAsLong(), confirmation.expiresAtNanos())) {
            return Result.EXPIRED;
        }
        confirmation.action().run();
        return Result.CONFIRMED;
    }

    private boolean expired(long now, long expiresAtNanos) {
        return now - expiresAtNanos >= 0;
    }

    private record PendingConfirmation(long expiresAtNanos, Runnable action) {
    }
}