package vn.valoria.land.service;

import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.integration.EconomyAdapter;
import vn.valoria.land.util.Sync;

import java.util.UUID;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.BooleanSupplier;

public final class EconomyService {
    private record BalanceSnapshot(double amount, long cachedAtMillis) {}
    private static final int MAX_BALANCE_CACHE_ENTRIES = 2048;
    private static final long BALANCE_CACHE_TTL_MILLIS = 30_000L;

    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final ConcurrentMap<String, CompletableFuture<Boolean>> operations = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, BalanceSnapshot> balanceCache = new ConcurrentHashMap<>();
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

    public double getBalanceSync(UUID player) {
        if (player == null || configManager.economyProvider().equals("NONE")) return 0.0;
        EconomyAdapter adapter = vault;
        if (!available || adapter == null) return 0.0;
        if (!org.bukkit.Bukkit.isPrimaryThread()) return 0.0;
        return adapter.balance(player);
    }

    public String format(double amount) {
        EconomyAdapter adapter = vault;
        return adapter == null ? String.format(java.util.Locale.ROOT, "%.2f", amount) : adapter.format(amount);
    }

    /** Returns only a recent cached balance; this method never calls Vault. */
    public double getCachedBalance(UUID player) {
        if (player == null || configManager.economyProvider().equals("NONE")) return 0.0;
        BalanceSnapshot snapshot = balanceCache.get(player);
        if (snapshot == null || System.currentTimeMillis() - snapshot.cachedAtMillis() > BALANCE_CACHE_TTL_MILLIS) {
            return 0.0;
        }
        return snapshot.amount();
    }

    /** Schedules a Vault balance read on a later server tick and caches the result. */
    public CompletableFuture<Double> refreshBalance(UUID player) {
        if (player == null) return CompletableFuture.completedFuture(0.0);
        if (configManager.economyProvider().equals("NONE")) {
            cacheBalance(player, 0.0);
            return CompletableFuture.completedFuture(0.0);
        }
        CompletableFuture<Double> result = new CompletableFuture<>();
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    double amount = getBalanceSync(player);
                    if (!Double.isFinite(amount) || amount < 0) amount = 0.0;
                    cacheBalance(player, amount);
                    result.complete(amount);
                } catch (RuntimeException exception) {
                    result.completeExceptionally(exception);
                }
            });
        } catch (RuntimeException exception) {
            result.completeExceptionally(exception);
        }
        return result;
    }

    private void cacheBalance(UUID player, double amount) {
        if (balanceCache.size() >= MAX_BALANCE_CACHE_ENTRIES && !balanceCache.containsKey(player)) {
            UUID oldestKey = balanceCache.entrySet().stream()
                    .min(java.util.Comparator.comparingLong(entry -> entry.getValue().cachedAtMillis()))
                    .map(Map.Entry::getKey).orElse(null);
            if (oldestKey != null) balanceCache.remove(oldestKey);
        }
        balanceCache.put(player, new BalanceSnapshot(amount, System.currentTimeMillis()));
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
        return Sync.main(plugin, operation::getAsBoolean);
    }
}
