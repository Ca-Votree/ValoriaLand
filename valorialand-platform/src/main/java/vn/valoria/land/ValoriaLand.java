package vn.valoria.land;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.provider.ValoriaLandProvider;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.service.EconomyService;
import vn.valoria.land.command.LandCommand;
import vn.valoria.land.command.LandAdminCommand;
import vn.valoria.land.listener.ProtectionListener;
import vn.valoria.land.listener.LandVisitListener;
import vn.valoria.land.scheduler.AuditRetentionScheduler;
import vn.valoria.land.scheduler.ContractExpirationScheduler;
import vn.valoria.land.service.LandAdminService;
import vn.valoria.land.service.WorldGuardLandService;
import vn.valoria.land.gui.LandMenu;
import vn.valoria.land.integration.WorldGuardRegionAdapter;
import vn.valoria.land.listener.WorldGuardWorldListener;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

public final class ValoriaLand extends JavaPlugin {
    private ConfigManager configManager;
    private DatabaseManager databaseManager;
    private MessageService messages;
    private EconomyService economyService;
    private ValoriaLandApiImpl api;
    private LandMenu landMenu;
    private LandVisitListener landVisitListener;
    private ContractExpirationScheduler expirationScheduler;
    private AuditRetentionScheduler auditRetentionScheduler;
    private WorldGuardLandService worldGuardLandService;

    @Override
    public void onEnable() {
        Set<String> enabledPlugins = Arrays.stream(getServer().getPluginManager().getPlugins())
                .filter(org.bukkit.plugin.Plugin::isEnabled)
                .map(org.bukkit.plugin.Plugin::getName)
                .collect(Collectors.toSet());
        IntegrationRegistry.Report integrations = IntegrationRegistry.inspect(enabledPlugins);
        if (!integrations.missingRequired().isEmpty()) {
            getLogger().severe("Required plugins are not enabled: " + integrations.missingRequired());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info("Optional integrations available: " + integrations.availableOptional());

        saveDefaultConfig();
        saveResource("settings/rental.yml", false);
        saveResource("messages/vi_VN.yml", false);
        saveResource("messages/en_US.yml", false);
        saveResource("gui/menu.yml", false);
        configManager = new ConfigManager(this);
        if (!configManager.load()) {
            getLogger().severe("Configuration validation failed; plugin remains in safe mode.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        messages = new MessageService(this, configManager);
        economyService = new EconomyService(this, configManager);
        if (configManager.economyProvider().equals("VAULT") && !economyService.isAvailable()) {
            getLogger().severe("No Vault Economy service is registered; configure an economy provider or set economy.provider to NONE.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        databaseManager = new DatabaseManager(this);
        if (!databaseManager.initialize()) {
            getLogger().severe("Database initialization failed.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        api = new ValoriaLandApiImpl(this, databaseManager, configManager, economyService);
        landMenu = new LandMenu(this, api, messages);
        landVisitListener = new LandVisitListener(this, databaseManager, configManager, messages);
        expirationScheduler = new ContractExpirationScheduler(this, databaseManager);
        auditRetentionScheduler = new AuditRetentionScheduler(this, databaseManager,
                configManager.config().getInt("audit.retention-days", 365));
        worldGuardLandService = new WorldGuardLandService(
                this, databaseManager, new WorldGuardRegionAdapter());
        ValoriaLandProvider.register(api);
        getServer().getServicesManager().register(
                vn.valoria.land.api.ValoriaLandAPI.class, api, this,
                org.bukkit.plugin.ServicePriority.Normal);
        registerCommands();
        getServer().getPluginManager().registerEvents(landMenu, this);
        getServer().getPluginManager().registerEvents(landVisitListener, this);
        getServer().getPluginManager().registerEvents(new ProtectionListener(api), this);
        getServer().getPluginManager().registerEvents(new WorldGuardWorldListener(worldGuardLandService), this);
        landVisitListener.start();
        expirationScheduler.start();
        auditRetentionScheduler.start();
        worldGuardLandService.startReconciliation();
        getLogger().info("ValoriaLand enabled.");
    }

    @Override
    public void onDisable() {
        if (expirationScheduler != null) expirationScheduler.stop();
        if (auditRetentionScheduler != null) auditRetentionScheduler.stop();
        if (worldGuardLandService != null) worldGuardLandService.stopReconciliation();
        if (landVisitListener != null) landVisitListener.stop();
        ValoriaLandProvider.unregister(api);
        if (databaseManager != null) databaseManager.close();
    }

    private void stopSchedulersForRestore() {
        if (expirationScheduler != null) expirationScheduler.stop();
        if (auditRetentionScheduler != null) auditRetentionScheduler.stop();
        if (worldGuardLandService != null) worldGuardLandService.stopReconciliation();
        if (landVisitListener != null) landVisitListener.stop();
    }

    private void registerCommands() {
        LandCommand landCommand = new LandCommand(this, api, messages, landMenu);
        LandAdminCommand adminCommand = new LandAdminCommand(
                this, api, messages, configManager, new LandAdminService(this, databaseManager),
                landMenu, landVisitListener, databaseManager, worldGuardLandService,
                this::stopSchedulersForRestore);
        getCommand("land").setExecutor(landCommand);
        getCommand("land").setTabCompleter(landCommand);
        getCommand("landadmin").setExecutor(adminCommand);
        getCommand("landadmin").setTabCompleter(adminCommand);
    }

    public ConfigManager configManager() { return configManager; }
    public DatabaseManager databaseManager() { return databaseManager; }
    public MessageService messages() { return messages; }
    public EconomyService economyService() { return economyService; }
    public ValoriaLandApiImpl api() { return api; }
}
