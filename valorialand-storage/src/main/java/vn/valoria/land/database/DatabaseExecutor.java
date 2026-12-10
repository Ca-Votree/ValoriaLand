package vn.valoria.land.database;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

final class DatabaseExecutor implements AutoCloseable {
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "ValoriaLand-DB");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger pending = new AtomicInteger();

    CompletableFuture<Void> runAsync(Runnable task) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Database executor is closed"));
        }
        pending.incrementAndGet();
        try {
            return CompletableFuture.runAsync(() -> {
                try {
                    task.run();
                } finally {
                    pending.decrementAndGet();
                }
            }, executor);
        } catch (RejectedExecutionException exception) {
            pending.decrementAndGet();
            return CompletableFuture.failedFuture(exception);
        }
    }

    <T> CompletableFuture<T> supplyAsync(Supplier<T> task) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Database executor is closed"));
        }
        pending.incrementAndGet();
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return task.get();
                } finally {
                    pending.decrementAndGet();
                }
            }, executor);
        } catch (RejectedExecutionException exception) {
            pending.decrementAndGet();
            return CompletableFuture.failedFuture(exception);
        }
    }

    int pendingCount() {
        return pending.get();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    boolean isTerminated() {
        return executor.isTerminated();
    }
}
