package vn.valoria.land.integration;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.UUID;

public final class VaultEconomyAdapter {
    private Economy economy;

    public boolean connect() {
        RegisteredServiceProvider<Economy> provider =
                Bukkit.getServicesManager().getRegistration(Economy.class);
        if (provider == null) return false;
        economy = provider.getProvider();
        return economy != null;
    }

    public boolean withdraw(UUID player, double amount) {
        if (economy == null) return false;
        OfflinePlayer offline = Bukkit.getOfflinePlayer(player);
        return economy.has(offline, amount) && economy.withdrawPlayer(offline, amount).transactionSuccess();
    }

    public boolean deposit(UUID player, double amount) {
        if (economy == null) return false;
        return economy.depositPlayer(Bukkit.getOfflinePlayer(player), amount).transactionSuccess();
    }

    public double balance(UUID player) {
        return economy == null ? 0 : economy.getBalance(Bukkit.getOfflinePlayer(player));
    }
}
