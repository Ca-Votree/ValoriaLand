package vn.valoria.land;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.BoundingBox2D;
import vn.valoria.land.api.model.LandGeometry;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.api.provider.ValoriaLandProvider;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.database.SaleSignRepository;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.service.EconomyService;
import vn.valoria.land.command.LandCommand;
import vn.valoria.land.command.LandAdminCommand;
import vn.valoria.land.listener.ProtectionListener;
import vn.valoria.land.listener.LandVisitListener;
import vn.valoria.land.listener.PlayerChatPatternCaptureListener;
import vn.valoria.land.scheduler.AuditRetentionScheduler;
import vn.valoria.land.scheduler.ContractExpirationScheduler;
import vn.valoria.land.service.LandAdminService;
import vn.valoria.land.service.SelectionManager;
import vn.valoria.land.service.WorldGuardLandService;
import vn.valoria.land.service.RegionSyncPort;
import vn.valoria.land.gui.GuiEngine;
import vn.valoria.land.integration.WorldGuardRegionAdapter;
import vn.valoria.land.listener.SaleSignListener;
import vn.valoria.land.listener.WorldGuardWorldListener;
import vn.valoria.land.permission.PermissionNodes;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.Optional;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class ValoriaLand extends JavaPlugin {
    private ConfigManager configManager;
    private DatabaseManager databaseManager;
    private MessageService messages;
    private EconomyService economyService;
    private ValoriaLandApiImpl api;
    private GuiEngine guiEngine;
    private PlayerChatPatternCaptureListener chatPatternCaptureListener;
    private LandAdminService adminService;
    private LandVisitListener landVisitListener;
    private ContractExpirationScheduler expirationScheduler;
    private AuditRetentionScheduler auditRetentionScheduler;
    private WorldGuardLandService worldGuardLandService;
    private SelectionManager selectionManager;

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
        api.transactionService().setManualReviewListener(transaction ->
                vn.valoria.land.util.Sync.main(this, () -> Bukkit.getOnlinePlayers().stream()
                        .filter(player -> player.hasPermission(PermissionNodes.ADMIN_TX))
                        .forEach(player -> messages.send(player, "admin.tx_manual_review_alert",
                                Map.of("id", transaction.id().toString(),
                                        "land_id", String.valueOf(transaction.landId()))))));
        adminService = new LandAdminService(this, databaseManager, api.spatialIndex(), configManager);
        guiEngine = new GuiEngine(this, api, adminService, messages);
        selectionManager = new SelectionManager(configManager, enabledPlugins.contains("WorldEdit"));
        guiEngine.setCreateLandHandler((player, landId) -> {
            if (!player.hasPermission(PermissionNodes.ADMIN_CREATE)) {
                messages.send(player, "general.no_permission");
                return;
            }
            SelectionManager.ValidationResult selection = selectionManager.finishAndResolve(player);
            if (!selection.valid()) {
                messages.send(player, selection.messageKey(), selection.placeholders());
                return;
            }
            if (!(selection.geometry() instanceof vn.valoria.land.geometry.RectangleGeometry geometry)) {
                messages.send(player, "admin.selection_invalid", Map.of("reason", "Only rectangles are supported."));
                return;
            }
            World world = Bukkit.getWorld(geometry.getWorldName());
            if (world == null) {
                messages.send(player, "admin.selection_invalid", Map.of("reason", "The selected world is not loaded."));
                return;
            }
            adminService.createForAdmin(player, landId, world.getUID(), geometry).whenComplete((result, error) ->
                    vn.valoria.land.util.Sync.main(this, () -> {
                        if (error != null || result == null) {
                            getLogger().warning("GUI land creation failed for " + landId
                                    + (error == null ? "" : ": " + error.getMessage()));
                            messages.send(player, "general.error");
                            return;
                        }
                        messages.send(player, result.messageKey(), Map.of("id", landId));
                        if (result.success()) {
                            selectionManager.cancel(player);
                            api.refreshLandCache(landId);
                            guiEngine.openMenu(player, "admin-dashboard");
                        }
                    }));
        });
        guiEngine.setTeleportHandler(this::teleportToLand);
        chatPatternCaptureListener = new PlayerChatPatternCaptureListener(this, api, guiEngine, messages);
        guiEngine.setChatPatternCaptureHandler(chatPatternCaptureListener::beginCapture);
        guiEngine.setBorderPreviewHandler((player, landId) -> api.spatialIndex().getGeometry(landId)
                .ifPresentOrElse(geometry -> selectionManager.showBorder(player, geometry),
                        () -> messages.send(player, "general.unknown_land")));
        landVisitListener = new LandVisitListener(this, databaseManager, configManager, messages, api);
        expirationScheduler = new ContractExpirationScheduler(
                this, databaseManager, configManager, api, messages);
        auditRetentionScheduler = new AuditRetentionScheduler(this, databaseManager,
                configManager.config().getInt("audit.retention-days", 365));
        worldGuardLandService = new WorldGuardLandService(
                this, databaseManager, new WorldGuardRegionAdapter());
        RegionSyncPort regionSyncPort = new RegionSyncPort() {
            @Override
            public java.util.concurrent.CompletableFuture<Boolean> syncLand(String landId) {
                return api.getRegionAccess(landId).thenCompose(access -> {
                    if (access.isEmpty()) return java.util.concurrent.CompletableFuture.completedFuture(false);
                    Optional<LandGeometry> geometry = api.spatialIndex().getGeometry(landId);
                    if (geometry.isEmpty()) return java.util.concurrent.CompletableFuture.completedFuture(false);
                    return vn.valoria.land.util.Sync.main(ValoriaLand.this, () -> {
                        World world = Bukkit.getWorld(geometry.get().getWorldName());
                        if (world == null) throw new IllegalStateException(
                                "Land world is not loaded: " + geometry.get().getWorldName());
                        Map<String, String> flags = access.get().land().status() == LandStatus.MAINTENANCE
                                || access.get().land().status() == LandStatus.DISABLED
                                ? Map.of("build", "deny") : Map.of();
                        return worldGuardLandService.synchronizeGeometry(landId, world, geometry.get(),
                                access.get().holder(), access.get().members(), flags)
                                .thenApply(mapping -> true);
                    }).thenCompose(future -> future);
                }).whenComplete((synced, error) -> {
                    if (error != null || !Boolean.TRUE.equals(synced)) {
                        getLogger().warning("Could not synchronize WorldGuard access for land " + landId
                                + (error == null ? "" : ": " + error.getMessage()));
                    }
                });
            }

            @Override
            public java.util.concurrent.CompletableFuture<Boolean> deleteLandRegion(String landId) {
                return worldGuardLandService.debug(landId).thenCompose(debug ->
                        "UNMAPPED".equals(debug.state())
                                ? java.util.concurrent.CompletableFuture.completedFuture(true)
                                : worldGuardLandService.delete(landId));
            }
        };
        api.setRegionSyncPort(regionSyncPort);
        adminService.setRegionSyncPort(regionSyncPort);
        adminService.setCacheRefreshHook(api::refreshLandCache);
        ValoriaLandProvider.register(api);
        getServer().getServicesManager().register(
                vn.valoria.land.api.ValoriaLandAPI.class, api, this,
                org.bukkit.plugin.ServicePriority.Normal);
        registerCommands();
        getServer().getPluginManager().registerEvents(guiEngine, this);
        getServer().getPluginManager().registerEvents(landVisitListener, this);
        getServer().getPluginManager().registerEvents(chatPatternCaptureListener, this);
        getServer().getPluginManager().registerEvents(new SaleSignListener(
                this, api, guiEngine, messages, new SaleSignRepository(databaseManager)), this);
        getServer().getPluginManager().registerEvents(new ProtectionListener(this, api, messages), this);
        getServer().getPluginManager().registerEvents(new WorldGuardWorldListener(worldGuardLandService), this);
        landVisitListener.start();
        api.transactionService().recoverIncomplete(api::createRollForwardCommitter, transaction -> {
            if (transaction.landId() != null) {
                api.refreshLandCache(transaction.landId());
                api.regionSyncPort().syncLand(transaction.landId());
            }
        })
                .whenComplete((report, error) -> {
                    if (error != null) {
                        getLogger().severe("Transaction recovery failed: " + error.getMessage());
                    } else {
                        getLogger().info("Transaction recovery completed: failedReleased=" + report.failedReleased()
                                + ", manualReview=" + report.manualReview()
                                + ", rolledForward=" + report.rolledForward()
                                + ", completedStep5=" + report.completedStep5()
                                + ", refunded=" + report.refunded());
                    }
                });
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
        LandCommand landCommand = new LandCommand(this, api, messages, guiEngine);
        LandAdminCommand adminCommand = new LandAdminCommand(
                this, api, messages, configManager, adminService,
                guiEngine, selectionManager, landVisitListener, databaseManager, worldGuardLandService,
                this::stopSchedulersForRestore);
        getCommand("land").setExecutor(landCommand);
        getCommand("land").setTabCompleter(landCommand);
        getCommand("landadmin").setExecutor(adminCommand);
        getCommand("landadmin").setTabCompleter(adminCommand);
    }

    private void teleportToLand(Player player, String landId) {
        Optional<vn.valoria.land.api.model.Land> land = api.getCachedLand(landId);
        if (land.isEmpty()) {
            messages.send(player, "general.unknown_land");
            return;
        }
        boolean owner = api.getCachedHolder(landId).filter(player.getUniqueId()::equals).isPresent();
        if (land.get().status() != LandStatus.AVAILABLE && !owner && !player.hasPermission(PermissionNodes.ADMIN)) {
            messages.send(player, "general.no_permission");
            return;
        }
        Optional<LandGeometry> geometry = api.spatialIndex().getGeometry(landId);
        if (geometry.isEmpty()) {
            messages.send(player, "general.error");
            return;
        }
        World world = Bukkit.getWorld(geometry.get().getWorldName());
        if (world == null) {
            messages.send(player, "general.error");
            return;
        }
        Location destination = findSafeLandLocation(player, world, geometry.get());
        if (destination == null || !player.teleport(destination)) {
            messages.send(player, "general.error");
        }
    }

    private Location findSafeLandLocation(Player player, World world, LandGeometry geometry) {
        BoundingBox2D bounds = geometry.getBounds();
        int centerX = bounds.minX() + (bounds.maxX() - bounds.minX()) / 2;
        int centerZ = bounds.minZ() + (bounds.maxZ() - bounds.minZ()) / 2;
        for (int radius = 0; radius <= 8; radius++) {
            for (int offsetX = -radius; offsetX <= radius; offsetX++) {
                for (int offsetZ = -radius; offsetZ <= radius; offsetZ++) {
                    if (Math.max(Math.abs(offsetX), Math.abs(offsetZ)) != radius) continue;
                    int x = centerX + offsetX;
                    int z = centerZ + offsetZ;
                    if (!geometry.contains(x, z)) continue;
                    int groundY = world.getHighestBlockYAt(x, z);
                    int feetY = Math.max(groundY + 1, geometry.getMinY());
                    if (feetY + 1 > geometry.getMaxY()
                            || feetY + 1 >= world.getMaxHeight()
                            || !geometry.contains(x, feetY, z)
                            || !geometry.contains(x, feetY + 1, z)) continue;
                    Block ground = world.getBlockAt(x, feetY - 1, z);
                    Block feet = world.getBlockAt(x, feetY, z);
                    Block head = world.getBlockAt(x, feetY + 1, z);
                    if (ground.isSolid() && !ground.isLiquid()
                            && feet.isPassable() && !feet.isLiquid()
                            && head.isPassable() && !head.isLiquid()) {
                        return new Location(world, x + 0.5, feetY, z + 0.5,
                                player.getYaw(), player.getPitch());
                    }
                }
            }
        }
        return null;
    }

    public ConfigManager configManager() { return configManager; }
    public DatabaseManager databaseManager() { return databaseManager; }
    public MessageService messages() { return messages; }
    public EconomyService economyService() { return economyService; }
    public ValoriaLandApiImpl api() { return api; }
}
