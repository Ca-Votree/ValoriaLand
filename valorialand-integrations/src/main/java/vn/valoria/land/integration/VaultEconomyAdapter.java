package vn.valoria.land.integration;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.UUID;

public final class VaultEconomyAdapter implements EconomyAdapter {
    private Economy economy;

    @Override
    public boolean connect() {
        RegisteredServiceProvider<Economy> provider =
                Bukkit.getServicesManager().getRegistration(Economy.class);
        if (provider == null) return false;
        economy = provider.getProvider();
        return economy != null;
    }

    @Override
    public boolean withdraw(UUID player, double amount) {
        if (economy == null || !Double.isFinite(amount) || amount < 0) return false;
        OfflinePlayer offline = Bukkit.getOfflinePlayer(player);
        return economy.has(offline, amount) && economy.withdrawPlayer(offline, amount).transactionSuccess();
    }

    @Override
    public boolean deposit(UUID player, double amount) {
        if (economy == null || !Double.isFinite(amount) || amount < 0) return false;
        return economy.depositPlayer(Bukkit.getOfflinePlayer(player), amount).transactionSuccess();
    }

    @Override
    public double balance(UUID player) {
        return economy == null ? 0.0 : economy.getBalance(Bukkit.getOfflinePlayer(player));
    }

    @Override
    public String format(double amount) {
        return economy == null ? Double.toString(amount) : economy.format(amount);
    }
}
