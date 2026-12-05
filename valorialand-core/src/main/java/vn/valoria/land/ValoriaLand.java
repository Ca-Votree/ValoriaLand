package vn.valoria.land;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.provider.ValoriaLandProvider;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.command.LandCommand;
import vn.valoria.land.command.LandAdminCommand;
import vn.valoria.land.listener.ProtectionListener;
import vn.valoria.land.scheduler.ContractExpirationScheduler;
import vn.valoria.land.service.LandAdminService;

import java.nio.file.Files;

public final class ValoriaLand extends JavaPlugin {
    private ConfigManager configManager;
    private DatabaseManager databaseManager;
    private MessageService messages;
    private ValoriaLandApiImpl api;
    private ContractExpirationScheduler expirationScheduler;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResource("settings/rental.yml", false);
        saveResource("messages/vi_VN.yml", false);
        saveResource("messages/en_US.yml", false);
        configManager = new ConfigManager(this);
        if (!configManager.load()) {
            getLogger().severe("Configuration validation failed; plugin remains in safe mode.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        messages = new MessageService(this, configManager);
        databaseManager = new DatabaseManager(this);
        if (!databaseManager.initialize()) {
            getLogger().severe("Database initialization failed.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        api = new ValoriaLandApiImpl(this, databaseManager);
        ValoriaLandProvider.register(api);
        getServer().getServicesManager().register(
                vn.valoria.land.api.ValoriaLandAPI.class, api, this,
                org.bukkit.plugin.ServicePriority.Normal);
        registerCommands();
        getServer().getPluginManager().registerEvents(new ProtectionListener(api), this);
        expirationScheduler = new ContractExpirationScheduler(this, databaseManager);
        expirationScheduler.start();
        getLogger().info("ValoriaLand enabled.");
    }

    @Override
    public void onDisable() {
        if (expirationScheduler != null) expirationScheduler.stop();
        ValoriaLandProvider.unregister(api);
        if (databaseManager != null) databaseManager.close();
    }

    private void registerCommands() {
        LandCommand landCommand = new LandCommand(this, api, messages);
        LandAdminCommand adminCommand = new LandAdminCommand(
                this, api, messages, configManager, new LandAdminService(this, databaseManager));
        getCommand("land").setExecutor(landCommand);
        getCommand("land").setTabCompleter(landCommand);
        getCommand("landadmin").setExecutor(adminCommand);
        getCommand("landadmin").setTabCompleter(adminCommand);
    }

    public ConfigManager configManager() { return configManager; }
    public DatabaseManager databaseManager() { return databaseManager; }
    public MessageService messages() { return messages; }
    public ValoriaLandApiImpl api() { return api; }
}
