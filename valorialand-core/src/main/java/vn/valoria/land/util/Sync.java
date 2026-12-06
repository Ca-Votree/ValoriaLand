package vn.valoria.land.util;

import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class Sync {
    private Sync() {
    }

    /**
     * Runs an operation on the server thread and completes exceptionally if the plugin is disabled.
     *
     * @param plugin owning plugin
     * @param operation operation that must run on the server thread
     * @param <T> operation result type
     * @return future completed with the operation result
     */
    public static <T> CompletableFuture<T> main(JavaPlugin plugin, Supplier<T> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable task = () -> {
            if (!plugin.isEnabled()) {
                result.completeExceptionally(new IllegalStateException("Plugin is disabled"));
                return;
            }
            try {
                result.complete(operation.get());
            } catch (RuntimeException exception) {
                result.completeExceptionally(exception);
            }
        };

        if (!plugin.isEnabled()) {
            result.completeExceptionally(new IllegalStateException("Plugin is disabled"));
        } else if (plugin.getServer().isPrimaryThread()) {
            task.run();
        } else {
            try {
                plugin.getServer().getScheduler().runTask(plugin, task);
            } catch (RuntimeException exception) {
                result.completeExceptionally(exception);
            }
        }
        return result;
    }

    /**
     * Runs an action on the server thread.
     *
     * @param plugin owning plugin
     * @param operation action that must run on the server thread
     * @return future completed when the action has run
     */
    public static CompletableFuture<Void> main(JavaPlugin plugin, Runnable operation) {
        return main(plugin, () -> {
            operation.run();
            return null;
        });
    }
}