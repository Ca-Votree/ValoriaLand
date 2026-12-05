package vn.valoria.land.service;

import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.integration.EconomyAdapter;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.BooleanSupplier;

public final class EconomyService {
    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final ConcurrentMap<String, CompletableFuture<Boolean>> operations = new ConcurrentHashMap<>();
    private volatile EconomyAdapter vault;
    private volatile boolean available;

    public EconomyService(JavaPlugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        reload();
    }

    public synchronized void reload() {
        vault = null;
        if (configManager.economyProvider().equals("NONE")) {
            available = true;
            return;
        }
        if (!plugin.getServer().getPluginManager().isPluginEnabled("Vault")) {
            available = false;
            plugin.getLogger().warning("Economy provider is set to VAULT, but Vault is not enabled. "
                    + "Rentals and purchases will be blocked.");
            return;
        }
        EconomyAdapter adapter;
        try {
            Class<?> adapterClass = Class.forName(
                    "vn.valoria.land.integration.VaultEconomyAdapter", true, plugin.getClass().getClassLoader());
            adapter = (EconomyAdapter) adapterClass.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException | NoClassDefFoundError exception) {
            available = false;
            plugin.getLogger().warning("Vault economy adapter is unavailable: " + exception.getMessage());
            return;
        } catch (ReflectiveOperationException exception) {
            available = false;
            plugin.getLogger().warning("Could not initialize Vault economy adapter: " + exception.getMessage());
            return;
        }
        if (!adapter.connect()) {
            available = false;
            plugin.getLogger().warning("Economy provider is set to VAULT, but no Vault economy service "
                    + "is registered. Rentals and purchases will be blocked.");
            return;
        }
        vault = adapter;
        available = true;
    }

    public boolean isAvailable() {
        return available;
    }

    public String format(double amount) {
        EconomyAdapter adapter = vault;
        return adapter == null ? String.format(java.util.Locale.ROOT, "%.2f", amount) : adapter.format(amount);
    }

    public CompletableFuture<Boolean> withdraw(UUID player, double amount, String idempotencyKey) {
        if (amount < 0 || !Double.isFinite(amount)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid withdrawal amount."));
        }
        return once("withdraw", idempotencyKey, () -> {
            if (configManager.economyProvider().equals("NONE")) return CompletableFuture.completedFuture(true);
            EconomyAdapter adapter = vault;
            if (!available || adapter == null) return CompletableFuture.completedFuture(false);
            return runOnMainThread(() -> adapter.withdraw(player, amount));
        });
    }

    public CompletableFuture<Boolean> deposit(UUID player, double amount, String idempotencyKey) {
        if (amount < 0 || !Double.isFinite(amount)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid deposit amount."));
        }
        return once("deposit", idempotencyKey, () -> {
            if (configManager.economyProvider().equals("NONE")) return CompletableFuture.completedFuture(true);
            EconomyAdapter adapter = vault;
            if (!available || adapter == null) return CompletableFuture.completedFuture(false);
            return runOnMainThread(() -> adapter.deposit(player, amount));
        });
    }

    private CompletableFuture<Boolean> once(String action, String idempotencyKey,
                                             java.util.function.Supplier<CompletableFuture<Boolean>> operation) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Idempotency key is required."));
        }
        return operations.computeIfAbsent(action + ":" + idempotencyKey, ignored -> operation.get());
    }

    private CompletableFuture<Boolean> runOnMainThread(BooleanSupplier operation) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                result.complete(operation.getAsBoolean());
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("Vault economy operation failed: " + exception.getMessage());
                result.completeExceptionally(exception);
            }
        };
        if (plugin.getServer().isPrimaryThread()) {
            task.run();
        } else {
            try {
                plugin.getServer().getScheduler().runTask(plugin, task);
            } catch (RuntimeException exception) {
                plugin.getLogger().warning("Could not schedule Vault economy operation: " + exception.getMessage());
                result.completeExceptionally(exception);
            }
        }
        return result;
    }
}
