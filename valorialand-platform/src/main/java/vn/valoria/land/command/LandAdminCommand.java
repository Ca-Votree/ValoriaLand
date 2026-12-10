package vn.valoria.land.command;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.TransferResult;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockKeyKind;
import vn.valoria.land.api.model.BlockRuleAction;
import vn.valoria.land.api.model.LandRole;
import vn.valoria.land.api.model.Location3D;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.BackupManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.geometry.RectangleGeometry;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.LandAdminService;
import vn.valoria.land.service.WorldGuardLandService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.service.SelectionManager;
import vn.valoria.land.service.TransactionService;
import vn.valoria.land.gui.GuiEngine;
import vn.valoria.land.listener.LandVisitListener;
import vn.valoria.land.permission.PermissionNodes;
import vn.valoria.land.util.Sync;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.sql.Connection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

public final class LandAdminCommand implements TabExecutor {
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;
    private final ConfigManager configManager;
    private final LandAdminService adminService;
    private final GuiEngine guiEngine;
    private final LandVisitListener landVisitListener;
    private final DatabaseManager databaseManager;
    private final Runnable stopSchedulers;
    private final WorldGuardLandService worldGuardLandService;
    private final SelectionManager selectionManager;
    private final ConfirmationRegistry confirmations = new ConfirmationRegistry();

    public LandAdminCommand(JavaPlugin plugin, ValoriaLandApiImpl api, MessageService messages,
                            ConfigManager configManager, LandAdminService adminService,
                            GuiEngine guiEngine, SelectionManager selectionManager, LandVisitListener landVisitListener,
                            DatabaseManager databaseManager, WorldGuardLandService worldGuardLandService,
                            Runnable stopSchedulers) {
        this.plugin = plugin;
        this.api = api;
        this.messages = messages;
        this.configManager = configManager;
        this.adminService = adminService;
        this.guiEngine = guiEngine;
        this.selectionManager = selectionManager;
        this.landVisitListener = landVisitListener;
        this.databaseManager = databaseManager;
        this.worldGuardLandService = worldGuardLandService;
        this.stopSchedulers = stopSchedulers;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String specialPermission = args.length == 0 ? "" : switch (args[0].toLowerCase(Locale.ROOT)) {
            case "tx" -> PermissionNodes.ADMIN_TX;
            case "blocks" -> PermissionNodes.ADMIN_BLOCKRULES;
            case "gui" -> PermissionNodes.ADMIN_GUI;
            default -> "";
        };
        if (!sender.hasPermission(PermissionNodes.ADMIN)
                && (specialPermission.isEmpty() || !sender.hasPermission(specialPermission))) {
            messages.send(sender, "general.no_permission");
            return true;
        }
        if (args.length == 0) {
            messages.send(sender, "admin.help");
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "help" -> messages.send(sender, "admin.help");
            case "status" -> status(sender);
            case "debug" -> debug(sender, args);
            case "confirm" -> confirm(sender);
            case "pos1", "pos2" -> setPosition(sender, subcommand);
            case "selection" -> selection(sender, args);
            case "create" -> create(sender, args);
            case "delete" -> delete(sender, args);
            case "edit" -> edit(sender, args);
            case "setprice" -> setPrice(sender, args);
            case "setduration" -> setDuration(sender, args);
            case "setdeposit" -> setDeposit(sender, args);
            case "settype" -> setType(sender, args);
            case "enable" -> setEnabled(sender, args, true);
            case "disable" -> setEnabled(sender, args, false);
            case "info" -> info(sender, args, false);
            case "list" -> list(sender);
            case "reload" -> reload(sender);
            case "backup" -> backup(sender);
            case "restore" -> restore(sender, args);
            case "export" -> export(sender);
            case "force-expire" -> forceExpire(sender, args);
            case "unlock" -> unlock(sender, args);
            case "reset" -> reset(sender, args);
            case "transfer" -> transfer(sender, args);
            case "tx" -> transactions(sender, args);
            case "blocks" -> blocks(sender, args);
            case "gui" -> gui(sender, args);
            case "setname" -> setName(sender, args);
            case "setspawn" -> setSpawn(sender, args);
            case "maintenance" -> maintenance(sender, args);
            default -> messages.send(sender, "command.unknown");
        }
        return true;
    }

    private void setPosition(CommandSender sender, String point) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player_only");
            return;
        }
        Location position = player.getLocation().getBlock().getLocation();
        if (point.equals("pos1")) selectionManager.setPos1(player, position);
        else selectionManager.setPos2(player, position);
        messages.send(player, point.equals("pos1") ? "admin.pos1_set" : "admin.pos2_set",
                Map.of("world", position.getWorld().getName(),
                        "x", Integer.toString(position.getBlockX()),
                        "y", Integer.toString(position.getBlockY()),
                        "z", Integer.toString(position.getBlockZ())));
    }

    private void selection(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player_only");
            return;
        }
        if (args.length != 2) {
            usage(sender, "/landadmin selection <pos1|pos2|cancel>");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "pos1", "pos2" -> setPosition(player, args[1].toLowerCase(Locale.ROOT));
            case "cancel" -> {
                selectionManager.cancel(player);
                messages.send(player, "admin.selection_cancelled");
            }
            default -> usage(sender, "/landadmin selection <pos1|pos2|cancel>");
        }
    }

    private void create(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player_only");
            return;
        }
        if (args.length != 2) {
            usage(sender, "/landadmin create <id>");
            return;
        }
        SelectionManager.ValidationResult selection = selectionManager.finishAndResolve(player);
        if (!selection.valid()) {
            messages.send(player, selection.messageKey(), selection.placeholders());
            return;
        }
        if (!(selection.geometry() instanceof RectangleGeometry geometry)) {
            messages.send(player, "admin.selection_invalid", Map.of("reason", "Only rectangle selections are supported."));
            return;
        }
        org.bukkit.World world = Bukkit.getWorld(geometry.getWorldName());
        if (world == null) {
            messages.send(player, "admin.selection_invalid", Map.of("reason", "The selected world is not loaded."));
            return;
        }
        complete(sender, adminService.create(args[1], world.getUID(), geometry, player.getUniqueId()),
                "Create land", result -> {
                    messages.send(sender, result.messageKey(), Map.of("id", args[1]));
                    if (result.success()) selectionManager.cancel(player);
                });
    }

    private void delete(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin delete <id>")) return;
        String landId = args[1];
        requestConfirmation(sender, "/landadmin delete " + landId,
            () -> deleteConfirmed(sender, landId));
        }

        private void deleteConfirmed(CommandSender sender, String landId) {
        complete(sender, adminService.delete(landId), "Delete land",
            result -> messages.send(sender, result.messageKey(), Map.of("id", landId)));
    }

    private void edit(CommandSender sender, String[] args) {
        if (args.length == 2) {
            info(sender, args, true);
            return;
        }
        if (args.length != 4) {
            usage(sender, "/landadmin edit <id> [price|duration|deposit|type|enabled] <value>");
            return;
        }
        String property = args[2].toLowerCase(Locale.ROOT);
        switch (property) {
            case "price" -> setPrice(sender, new String[]{"setprice", args[1], args[3]});
            case "duration" -> setDuration(sender, new String[]{"setduration", args[1], args[3]});
            case "deposit" -> setDeposit(sender, new String[]{"setdeposit", args[1], args[3]});
            case "type" -> setType(sender, new String[]{"settype", args[1], args[3]});
            case "enabled" -> {
                if (args[3].equalsIgnoreCase("true")) {
                    setEnabled(sender, new String[]{"enable", args[1]}, true);
                } else if (args[3].equalsIgnoreCase("false")) {
                    setEnabled(sender, new String[]{"disable", args[1]}, false);
                } else {
                    messages.send(sender, "admin.invalid_value");
                }
            }
            default -> usage(sender, "/landadmin edit <id> [price|duration|deposit|type|enabled] <value>");
        }
    }

    private void setPrice(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) {
            usage(sender, "/landadmin setprice <id> <price> [rent|sale]");
            return;
        }
        double price = parseNonNegative(sender, args[2]);
        if (Double.isNaN(price)) return;
        boolean sale = args.length == 4 && args[3].equalsIgnoreCase("sale");
        if (args.length == 4 && !sale && !args[3].equalsIgnoreCase("rent")) {
            messages.send(sender, "admin.invalid_value");
            return;
        }
        complete(sender, adminService.setPrice(args[1], price, sale), "Set land price",
                result -> messages.send(sender, result.messageKey(), Map.of("price", Double.toString(price))));
    }

    private void setDuration(CommandSender sender, String[] args) {
        if (args.length != 3) {
            usage(sender, "/landadmin setduration <id> <days>");
            return;
        }
        try {
            int days = Integer.parseInt(args[2]);
            if (days < 1 || days > 3650) {
                messages.send(sender, "admin.invalid_value");
                return;
            }
            complete(sender, adminService.setDuration(args[1], days), "Set rental duration",
                    result -> messages.send(sender, result.messageKey(), Map.of("days", Integer.toString(days))));
        } catch (NumberFormatException exception) {
            messages.send(sender, "admin.invalid_value");
        }
    }

    private void setDeposit(CommandSender sender, String[] args) {
        if (args.length != 3) {
            usage(sender, "/landadmin setdeposit <id> <amount>");
            return;
        }
        double deposit = parseNonNegative(sender, args[2]);
        if (Double.isNaN(deposit)) return;
        complete(sender, adminService.setDeposit(args[1], deposit), "Set rental deposit",
                result -> messages.send(sender, result.messageKey(), Map.of("amount", Double.toString(deposit))));
    }

    private void setType(CommandSender sender, String[] args) {
        if (args.length != 3) {
            usage(sender, "/landadmin settype <id> <type>");
            return;
        }
        String type = args[2].toLowerCase(Locale.ROOT);
        if (!api.getLandTypeAPI().getTypes().contains(type)) {
            messages.send(sender, "admin.invalid_type");
            return;
        }
        complete(sender, adminService.setType(args[1], type), "Set land type",
                result -> messages.send(sender, result.messageKey(), Map.of("type", type)));
    }

    private void setEnabled(CommandSender sender, String[] args, boolean enabled) {
        if (!hasLandId(sender, args, "/landadmin " + (enabled ? "enable" : "disable") + " <id>")) return;
        complete(sender, adminService.setEnabled(args[1], enabled),
                enabled ? "Enable land" : "Disable land",
                result -> messages.send(sender, result.messageKey(), Map.of("id", args[1])));
    }

    private void info(CommandSender sender, String[] args, boolean editing) {
        if (!hasLandId(sender, args, "/landadmin " + (editing ? "edit" : "info") + " <id>")) return;
        complete(sender, api.getLand(args[1]), "Get land information", optional ->
                optional.ifPresentOrElse(land -> {
                    messages.send(sender, "admin.land_info", Map.of(
                            "id", land.id(), "name", land.name(), "type", land.type(),
                            "status", land.status().name(), "world", String.valueOf(land.worldName()),
                            "area", Long.toString(land.area()),
                            "rental_price", Double.toString(land.rentalPrice()),
                            "sale_price", Double.toString(land.salePrice())));
                    if (editing) messages.send(sender, "admin.edit_help");
                }, () -> messages.send(sender, "general.unknown_land")));
    }

    private void list(CommandSender sender) {
        complete(sender, api.getLands(1, 54), "List lands", lands -> {
            messages.send(sender, "admin.land_list", Map.of("count", Integer.toString(lands.size())));
            lands.forEach(land -> messages.send(sender, "admin.land_entry", Map.of(
                    "id", land.id(), "name", land.name(), "status", land.status().name())));
        });
    }

    private void backup(CommandSender sender) {
        int keepCount = configManager.config().getInt("backup.keep-count", 10);
        complete(sender, databaseManager.supplyAsync(() -> {
            try {
                return databaseManager.createBackup(keepCount);
            } catch (IOException | java.sql.SQLException exception) {
                throw new CompletionException(exception);
            }
        }), "Create backup", archive -> messages.send(sender, "admin.backup_created",
                Map.of("file", archive.getName())));
    }

    private void export(CommandSender sender) {
        complete(sender, databaseManager.supplyAsync(() -> {
            try {
                Path directory = plugin.getDataFolder().toPath().resolve("exports");
                Files.createDirectories(directory);
                Path output = directory.resolve("lands-" + Instant.now().toEpochMilli() + ".json");
                try (Connection connection = databaseManager.getConnection()) {
                    Files.writeString(output, BackupManager.exportJson(connection), StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                }
                return output.getFileName().toString();
            } catch (IOException | java.sql.SQLException exception) {
                throw new CompletionException(exception);
            }
        }), "Export land data", file -> messages.send(sender, "admin.export_created",
                Map.of("file", file)));
    }

    private void restore(CommandSender sender, String[] args) {
        if (args.length != 2) {
            usage(sender, "/landadmin restore <backup-file>");
            return;
        }
        Path name = Path.of(args[1]);
        Path backupDirectory = plugin.getDataFolder().toPath().resolve("backups").toAbsolutePath().normalize();
        Path archive = backupDirectory.resolve(name).normalize();
        if (name.getNameCount() != 1 || !archive.startsWith(backupDirectory)
                || !Files.isRegularFile(archive)) {
            messages.send(sender, "admin.restore_invalid");
            return;
        }
        try {
            BackupManager.validateArchive(archive);
        } catch (IOException exception) {
            plugin.getLogger().warning("Rejected backup archive " + archive.getFileName()
                    + ": " + exception.getMessage());
            messages.send(sender, "admin.restore_invalid");
            return;
        }
        requestConfirmation(sender, "/landadmin restore " + archive.getFileName(),
                () -> restoreConfirmed(sender, archive));
    }

    private void restoreConfirmed(CommandSender sender, Path archive) {
        int keepCount = configManager.config().getInt("backup.keep-count", 10);
        File preRestoreBackup = null;
        boolean maintenanceStarted = false;
        try {
            stopSchedulers.run();
            databaseManager.quiesceForMaintenance();
            maintenanceStarted = true;
            preRestoreBackup = databaseManager.createBackup(keepCount);
            databaseManager.closeConnectionPool();
            BackupManager.restoreBackup(plugin.getDataFolder().toPath(), archive);
            messages.send(sender, "admin.restore_success", Map.of("file", archive.getFileName().toString()));
        } catch (Exception exception) {
            plugin.getLogger().severe("Backup restore failed: " + exception.getMessage());
            if (maintenanceStarted && preRestoreBackup != null) {
                try {
                    BackupManager.restoreBackup(plugin.getDataFolder().toPath(), preRestoreBackup.toPath());
                    plugin.getLogger().warning("Restored the automatic pre-restore backup after failure.");
                } catch (IOException rollbackException) {
                    plugin.getLogger().severe("Pre-restore rollback also failed: " + rollbackException.getMessage());
                }
            }
            messages.send(sender, "admin.restore_failed");
        } finally {
            Bukkit.getPluginManager().disablePlugin(plugin);
        }
    }

    private void status(CommandSender sender) {
        api.countIncompleteOrReviewTransactions().whenComplete((pending, error) -> Sync.main(plugin, () -> {
            if (error != null) {
                plugin.getLogger().warning("Could not read transaction status: " + error.getMessage());
            }
            String providers = api.providerRegistry().getProviders().stream()
                    .map(provider -> provider.providerId() + "="
                            + (provider.isReady() ? "READY" : "PENDING"))
                    .sorted().reduce((left, right) -> left + "," + right).orElse("none");
            var cacheStats = api.blockRulesService().cacheMetrics();
            String cache = cacheStats.hitRate() < 0
                    ? "n/a" : String.format(Locale.ROOT, "%.1f%% (%d/%d)",
                    cacheStats.hitRate() * 100.0,
                    cacheStats.hitCount(),
                    cacheStats.requestCount());
            messages.send(sender, "admin.status", Map.of(
                    "version", plugin.getDescription().getVersion(),
                    "server", plugin.getServer().getName() + " " + plugin.getServer().getVersion(),
                    "database", configManager.config().getString("database.type", "SQLITE"),
                    "economy", configManager.economyProvider(),
                    "lands", Integer.toString(api.cachedLands().size()),
                    "queue", Integer.toString(databaseManager.queuedOrActiveTasks()),
                    "pending_tx", Integer.toString(error == null && pending != null ? pending : 0),
                    "wg", Bukkit.getPluginManager().isPluginEnabled("WorldGuard") ? "enabled" : "unavailable",
                    "providers", providers,
                    "cache", cache));
        }));
    }

    private void debug(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin debug <id>")) return;
        String landId = args[1];
        worldGuardLandService.debug(landId).whenComplete((result, error) -> Sync.main(plugin, () -> {
            if (error != null) {
                plugin.getLogger().warning("WorldGuard debug failed for land " + landId + ": " + error.getMessage());
                messages.send(sender, "general.error");
                return;
            }
            messages.send(sender, "admin.region_debug", Map.of(
                    "id", result.landId(),
                    "state", result.state(),
                    "world", result.worldName(),
                    "region", result.regionId()));
        }));
    }

    private void requestConfirmation(CommandSender sender, String action, Runnable operation) {
        confirmations.request(sender.getName().toLowerCase(Locale.ROOT), operation);
        messages.send(sender, "admin.confirm_required", Map.of("action", action));
    }

    private void confirm(CommandSender sender) {
        ConfirmationRegistry.Result result = confirmations.confirm(sender.getName().toLowerCase(Locale.ROOT));
        if (result == ConfirmationRegistry.Result.MISSING) {
            messages.send(sender, "admin.confirm_missing");
        } else if (result == ConfirmationRegistry.Result.EXPIRED) {
            messages.send(sender, "admin.confirm_expired");
        }
    }

    private void reload(CommandSender sender) {
        if (!configManager.load()) {
            messages.send(sender, "admin.reload_failed");
            return;
        }
        if (!messages.reload()) {
            messages.send(sender, "admin.reload_failed");
            return;
        }
        if (!guiEngine.reload().isValid()) {
            messages.send(sender, "admin.reload_failed");
            return;
        }
        api.getLandTypeAPI().reload();
        api.reloadEconomy();
        api.reloadPricing();
        landVisitListener.refresh();
        messages.send(sender, "general.reload_success");
    }

    private void forceExpire(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin force-expire <id>")) return;
        String landId = args[1];
        requestConfirmation(sender, "/landadmin force-expire " + landId,
            () -> forceExpireConfirmed(sender, landId));
        }

        private void forceExpireConfirmed(CommandSender sender, String landId) {
        complete(sender, adminService.forceExpire(landId), "Force expire rental",
            result -> messages.send(sender, result.messageKey(), Map.of("id", landId)));
    }

    private void unlock(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin unlock <id>")) return;
        complete(sender, adminService.unlock(args[1]), "Unlock land",
                result -> messages.send(sender, result.messageKey(), Map.of("id", args[1])));
    }

    private void reset(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin reset <id>")) return;
        String landId = args[1];
        requestConfirmation(sender, "/landadmin reset " + landId,
            () -> resetConfirmed(sender, landId));
        }

        private void resetConfirmed(CommandSender sender, String landId) {
        complete(sender, adminService.reset(landId), "Reset land",
            result -> messages.send(sender, result.messageKey(), Map.of("id", landId)));
    }

    private void transfer(CommandSender sender, String[] args) {
        if (args.length != 3) {
            usage(sender, "/landadmin transfer <id> <player>");
            return;
        }
        Player target = Bukkit.getOnlinePlayers().stream()
                .filter(player -> player.getName().equalsIgnoreCase(args[2]))
                .findFirst().orElse(null);
        if (target == null) {
            messages.send(sender, "general.player_not_found");
            return;
        }
        String landId = args[1];
        UUID targetId = target.getUniqueId();
        requestConfirmation(sender, "/landadmin transfer " + landId + " " + target.getName(),
            () -> transferConfirmed(sender, landId, targetId));
        }

        private void transferConfirmed(CommandSender sender, String landId, UUID targetId) {
        complete(sender, api.getLand(landId), "Check land transfer", optional ->
                optional.ifPresentOrElse(land -> {
                    switch (land.status()) {
                        case RENTED -> complete(sender, api.getRental(land.id()), "Find active rental",
                                rental -> rental.ifPresentOrElse(active -> complete(sender,
                            api.transferRental(active.tenant(), targetId, land.id()),
                                                "Transfer rental", result -> messages.send(sender, result.messageKey())),
                                        () -> messages.send(sender, "admin.transfer_unavailable")));
                        case OWNED -> complete(sender, api.getOwnership(land.id()), "Find active owner",
                                ownership -> ownership.ifPresentOrElse(active -> complete(sender,
                            api.transferOwnership(active.owner(), targetId, land.id()),
                                                "Transfer ownership", result -> messages.send(sender, result.messageKey())),
                                        () -> messages.send(sender, "admin.transfer_unavailable")));
                        default -> messages.send(sender, "admin.transfer_unavailable");
                    }
                }, () -> messages.send(sender, "general.unknown_land")));
    }

    private void transactions(CommandSender sender, String[] args) {
        if (!sender.hasPermission(PermissionNodes.ADMIN_TX)) {
            messages.send(sender, "general.no_permission");
            return;
        }
        if (args.length == 2 && args[1].equalsIgnoreCase("list")) {
            complete(sender, api.getRecentTransactions(50), "List transactions", transactions -> {
                messages.send(sender, "admin.tx_list", Map.of("count", Integer.toString(transactions.size())));
                transactions.forEach(tx -> messages.send(sender, "admin.tx_entry", Map.of(
                        "id", tx.id().toString(), "type", tx.type(), "status", tx.status().name(),
                        "amount", api.formatAmount(tx.amount()), "land_id", String.valueOf(tx.landId()))));
            });
            return;
        }
        if (args.length == 3 && args[1].equalsIgnoreCase("info")) {
            UUID transactionId = parseTransactionId(sender, args[2]);
            if (transactionId == null) return;
            complete(sender, api.transactionService().repository().findById(transactionId),
                    "Get transaction", optional -> optional.ifPresentOrElse(tx -> {
                        messages.send(sender, "admin.tx_info", Map.of(
                                "id", tx.id().toString(), "type", tx.type(), "status", tx.status().name(),
                                "amount", api.formatAmount(tx.amount()), "land_id", String.valueOf(tx.landId()),
                                "details", MessageService.escapeUserInput(String.valueOf(tx.details())),
                                "failure", MessageService.escapeUserInput(String.valueOf(tx.failureReason()))));
                        complete(sender, api.transactionService().repository().getJournal(transactionId),
                                "Get transaction journal", entries -> entries.forEach(entry ->
                                        messages.send(sender, "admin.tx_journal", Map.of(
                                                "entry", entry.entryType(), "details",
                                                MessageService.escapeUserInput(String.valueOf(entry.details()))))));
                    }, () -> messages.send(sender, "admin.tx_not_found")));
            return;
        }
        if (args.length == 4 && args[1].equalsIgnoreCase("resolve")) {
            UUID transactionId = parseTransactionId(sender, args[2]);
            if (transactionId == null) return;
            TransactionService.ResolveAction action = switch (args[3].toLowerCase(Locale.ROOT)) {
                case "refund" -> TransactionService.ResolveAction.REFUND;
                case "commit" -> TransactionService.ResolveAction.COMMIT;
                case "release" -> TransactionService.ResolveAction.RELEASE;
                default -> null;
            };
            if (action == null) {
                usage(sender, "/landadmin tx resolve <id> <refund|commit|release>");
                return;
            }
            complete(sender, api.transactionService().repository().findById(transactionId)
                    .thenCompose(optional -> optional.map(tx -> {
                        return databaseManager.supplyAsync(() -> action == TransactionService.ResolveAction.COMMIT
                                        ? api.createRollForwardCommitter(tx).orElse(null) : null)
                                .thenCompose(committer -> {
                                    boolean reserve = "RENT".equals(tx.type()) || "PURCHASE".equals(tx.type());
                                    return api.transactionService().resolve(transactionId, action, committer, reserve,
                                            resolved -> {
                                                if (resolved.landId() != null) {
                                                    api.refreshLandCache(resolved.landId());
                                                    api.regionSyncPort().syncLand(resolved.landId());
                                                }
                                            });
                                });
                    }).orElseGet(() -> CompletableFuture.completedFuture(false))),
                    "Resolve transaction", resolved -> messages.send(sender,
                            resolved ? "admin.tx_resolved" : "admin.tx_resolve_failed",
                            Map.of("id", transactionId.toString(), "action", action.name().toLowerCase(Locale.ROOT))));
            return;
        }
        messages.send(sender, "command.usage", Map.of("usage",
                "/landadmin tx list|info <id>|resolve <id> <refund|commit|release>"));
    }

    private UUID parseTransactionId(CommandSender sender, String rawId) {
        try {
            return UUID.fromString(rawId);
        } catch (IllegalArgumentException exception) {
            messages.send(sender, "admin.tx_not_found");
            return null;
        }
    }

    private void blocks(CommandSender sender, String[] args) {
        if (!sender.hasPermission(PermissionNodes.ADMIN_BLOCKRULES)) {
            messages.send(sender, "general.no_permission");
            return;
        }
        if (args.length < 2) {
            usage(sender, "/landadmin blocks <test|explain|rules|set|reset|list-groups> ...");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "test" -> {
                if (args.length < 3) {
                    usage(sender, "/landadmin blocks test <pattern>");
                    return;
                }
                String pattern = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
                var result = api.blockRulesService().testPattern(pattern);
                boolean valid = result.warnings().isEmpty()
                        && (!result.positiveMask().isEmpty() || !result.negativeMask().isEmpty()
                        || !result.conditionals().isEmpty());
                messages.send(sender, "admin.blocks_test", Map.of(
                        "pattern", pattern, "valid", Boolean.toString(valid),
                        "matches", Integer.toString(result.positiveMask().cardinality()),
                        "warnings", Integer.toString(result.warnings().size())));
                result.warnings().forEach(warning -> messages.send(sender, "admin.blocks_issue",
                        Map.of("issue", warning)));
            }
            case "explain" -> explainBlocks(sender, args);
            case "rules" -> showBlockRules(sender, args);
            case "set" -> {
                if (args.length < 4) {
                    usage(sender, "/landadmin blocks set <landId> <restrictive-pattern>");
                    return;
                }
                String pattern = String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length));
                complete(sender, api.addLandBlockRuleForAllActions(args[2], pattern), "Set land block rule",
                        saved -> messages.send(sender, saved ? "admin.rule_saved" : "admin.pattern_invalid",
                                Map.of("land_id", args[2], "pattern", pattern)));
            }
            case "reset" -> {
                if (args.length < 4) {
                    usage(sender, "/landadmin blocks reset <landId> <restrictive-pattern>");
                    return;
                }
                String pattern = String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length));
                complete(sender, api.removeLandBlockRulePattern(args[2], pattern), "Reset land block rule",
                        removed -> messages.send(sender, removed ? "admin.rule_reset" : "admin.pattern_not_found",
                                Map.of("land_id", args[2], "pattern", pattern)));
            }
            case "list-groups" -> {
                java.util.Set<String> groups = new java.util.TreeSet<>(api.blockKeyRegistry().knownGroupNames());
                groups.addAll(api.blockRulesService().customGroupNames());
                messages.send(sender, "admin.groups_list", Map.of("groups", String.join(", ", groups)));
            }
            default -> usage(sender, "/landadmin blocks <test|explain|rules|set|reset|list-groups> ...");
        }
    }

    private void explainBlocks(CommandSender sender, String[] args) {
        if (args.length < 5 || args.length > 6) {
            usage(sender, "/landadmin blocks explain <landId> <action> <block-key> [player]");
            return;
        }
        BlockRuleAction action;
        BlockKey block;
        Player subject;
        try {
            action = BlockRuleAction.fromConfigKey(args[3]);
            block = args[4].contains(":")
                    ? BlockKey.parse(args[4], BlockKeyKind.CUSTOM_BLOCK) : BlockKey.vanilla(args[4]);
            subject = args.length == 6 ? Bukkit.getPlayerExact(args[5])
                    : sender instanceof Player player ? player : null;
            if (args.length == 6 && subject == null) {
                messages.send(sender, "general.player_not_found");
                return;
            }
        } catch (IllegalArgumentException exception) {
            messages.send(sender, "admin.invalid_value");
            return;
        }
        UUID playerId = subject == null ? null : subject.getUniqueId();
        complete(sender, api.getLand(args[2]), "Explain block rule", optional -> optional.ifPresentOrElse(land -> {
            LandRole role = api.resolveRole(playerId, land.id());
            var decision = api.blockRulesService().evaluate(playerId, land.id(), role, action, block);
            messages.send(sender, "admin.blocks_explain", Map.of(
                    "land_id", land.id(), "player", subject == null ? "console" : subject.getName(),
                    "action", action.configKey(), "block", block.canonicalName(),
                    "decision", decision.allowed() ? "ALLOW" : "DENY",
                    "rule_source", decision.ruleSource(), "reason", decision.reason()));
        }, () -> messages.send(sender, "general.unknown_land")));
    }

    private void showBlockRules(CommandSender sender, String[] args) {
        if (args.length != 2) {
            usage(sender, "/landadmin blocks rules");
            return;
        }
        YamlConfiguration rules = configManager.settings("block-rules");
        ConfigurationSection defaults = rules.getConfigurationSection("block-rules.default");
        messages.send(sender, "admin.blocks_rules_header", Map.of(
                "mode", rules.getString("block-rules.default-mode", "INHERIT"),
                "evaluation", rules.getString("block-rules.evaluation", "FIRST_MATCH")));
        if (defaults == null) return;
        for (String action : defaults.getKeys(false)) {
            ConfigurationSection section = defaults.getConfigurationSection(action);
            if (section == null) continue;
            messages.send(sender, "admin.blocks_rule_entry", Map.of(
                    "action", action,
                    "mode", section.getString("mode", "INHERIT"),
                    "patterns", String.join(", ", section.getStringList("list"))));
        }
    }

    private void gui(CommandSender sender, String[] args) {
        if (!sender.hasPermission(PermissionNodes.ADMIN_GUI)) {
            messages.send(sender, "general.no_permission");
            return;
        }
        if (args.length < 2) {
            usage(sender, "/landadmin gui <validate|reload|open|export-default> ...");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "validate", "reload" -> {
                if (args.length != 2) {
                    usage(sender, "/landadmin gui " + args[1].toLowerCase(Locale.ROOT));
                    return;
                }
                var report = args[1].equalsIgnoreCase("validate") ? guiEngine.validate() : guiEngine.reload();
                if (args[1].equalsIgnoreCase("validate")) {
                    messages.send(sender, "admin.gui_validated", Map.of(
                            "errors", Integer.toString(report.errors().size()),
                            "warnings", Integer.toString(report.warnings().size())));
                } else if (report.isValid()) {
                    messages.send(sender, "admin.gui_reloaded");
                } else {
                    messages.send(sender, "admin.gui_reload_failed", Map.of(
                            "error", String.join("; ", report.errors())));
                }
                report.errors().forEach(issue -> messages.send(sender, "admin.gui_issue", Map.of("issue", issue)));
                report.warnings().forEach(issue -> messages.send(sender, "admin.gui_issue", Map.of("issue", issue)));
            }
            case "open" -> openAdminGui(sender, args);
            case "export-default" -> {
                if (args.length != 2) {
                    usage(sender, "/landadmin gui export-default");
                    return;
                }
                int count = guiEngine.exportDefaults();
                messages.send(sender, count > 0 ? "admin.gui_exported" : "admin.gui_export_failed",
                        Map.of("count", Integer.toString(count)));
            }
            default -> usage(sender, "/landadmin gui <validate|reload|open|export-default> ...");
        }
    }

    private void openAdminGui(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) {
            usage(sender, "/landadmin gui open <menu> [player]");
            return;
        }
        Player target = args.length == 4 ? Bukkit.getPlayerExact(args[3])
                : sender instanceof Player player ? player : null;
        if (target == null) {
            messages.send(sender, args.length == 4 ? "general.player_not_found" : "general.player_only");
            return;
        }
        boolean opened = guiEngine.openMenu(target, args[2]);
        messages.send(sender, opened ? "admin.gui_opened" : "admin.gui_open_failed",
                Map.of("menu", args[2], "player", target.getName()));
    }

    private void setName(CommandSender sender, String[] args) {
        if (args.length < 3) {
            usage(sender, "/landadmin setname <id> <name>");
            return;
        }
        String name = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
        complete(sender, adminService.setName(args[1], name), "Set land name", result ->
                messages.send(sender, result.messageKey(), Map.of("id", args[1], "name", name)));
    }

    private void setSpawn(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player_only");
            return;
        }
        if (args.length != 2) {
            usage(sender, "/landadmin setspawn <id>");
            return;
        }
        Location location = player.getLocation();
        Location3D spawn = new Location3D(location.getWorld().getName(), location.getX(), location.getY(),
                location.getZ(), location.getYaw(), location.getPitch());
        complete(sender, adminService.setSpawn(args[1], spawn), "Set land spawn", result ->
                messages.send(sender, result.messageKey(), Map.of("id", args[1])));
    }

    private void maintenance(CommandSender sender, String[] args) {
        if (args.length != 3) {
            usage(sender, "/landadmin maintenance <id> <on|off>");
            return;
        }
        boolean enabled = switch (args[2].toLowerCase(Locale.ROOT)) {
            case "on" -> true;
            case "off" -> false;
            default -> {
                messages.send(sender, "admin.invalid_value");
                yield false;
            }
        };
        if (!args[2].equalsIgnoreCase("on") && !args[2].equalsIgnoreCase("off")) return;
        complete(sender, adminService.setMaintenance(args[1], enabled), "Set maintenance mode", result ->
                messages.send(sender, result.messageKey(), Map.of("id", args[1])));
    }

    private double parseNonNegative(CommandSender sender, String value) {
        try {
            double parsed = Double.parseDouble(value);
            if (!Double.isFinite(parsed) || parsed < 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            messages.send(sender, "admin.invalid_value");
            return Double.NaN;
        }
    }

    private boolean hasLandId(CommandSender sender, String[] args, String usage) {
        if (args.length == 2) return true;
        usage(sender, usage);
        return false;
    }

    private void usage(CommandSender sender, String usage) {
        messages.send(sender, "command.usage", Map.of("usage", usage));
    }

    private <T> void complete(CommandSender sender, CompletableFuture<T> future,
                              String operation, Consumer<T> action) {
        future.whenComplete((result, error) -> Sync.main(plugin, () -> {
            if (error != null) {
                plugin.getLogger().warning(operation + " failed: " + error.getMessage());
                messages.send(sender, "general.error");
                return;
            }
            action.accept(result);
        }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String specialPermission = args.length == 0 ? "" : switch (args[0].toLowerCase(Locale.ROOT)) {
            case "tx" -> PermissionNodes.ADMIN_TX;
            case "blocks" -> PermissionNodes.ADMIN_BLOCKRULES;
            case "gui" -> PermissionNodes.ADMIN_GUI;
            default -> "";
        };
        if (!sender.hasPermission(PermissionNodes.ADMIN)
                && (specialPermission.isEmpty() || !sender.hasPermission(specialPermission))) return List.of();
        if (args.length == 1) {
            List<String> commands = new ArrayList<>(List.of(
                    "help", "status", "debug", "confirm", "create", "delete", "edit", "setprice", "setduration", "setdeposit", "settype",
                    "enable", "disable", "info", "list", "reload", "backup", "restore", "export",
                    "force-expire", "unlock", "reset",
                    "transfer", "pos1", "pos2", "selection", "tx", "blocks", "gui",
                    "setname", "setspawn", "maintenance"));
            String prefix = args[0].toLowerCase(Locale.ROOT);
            commands.removeIf(value -> !value.startsWith(prefix));
            return commands;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("settype")) {
            return api.getLandTypeAPI().getTypes().stream()
                    .filter(type -> type.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("selection")) {
            return List.of("pos1", "pos2", "cancel").stream()
                    .filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("tx")) {
            return List.of("list", "info", "resolve").stream()
                    .filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("blocks")) {
            return List.of("test", "explain", "rules", "set", "reset", "list-groups").stream()
                    .filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("gui")) {
            return List.of("validate", "reload", "open", "export-default").stream()
                    .filter(value -> value.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("setname")
                || args[0].equalsIgnoreCase("setspawn") || args[0].equalsIgnoreCase("maintenance"))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return api.cachedLands().stream().map(Land::id)
                    .filter(id -> id.startsWith(prefix)).sorted().toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("maintenance")) {
            return List.of("on", "off");
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("blocks")
                && (args[1].equalsIgnoreCase("set") || args[1].equalsIgnoreCase("reset"))) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return api.cachedLands().stream().map(Land::id)
                    .filter(id -> id.startsWith(prefix)).sorted().toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("tx") && args[1].equalsIgnoreCase("resolve")) {
            return List.of("refund", "commit", "release");
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("transfer")) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
        }
        if (args.length == 4 && args[0].equalsIgnoreCase("setprice")) {
            return List.of("rent", "sale");
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("edit")) {
            return List.of("price", "duration", "deposit", "type", "enabled");
        }
        return List.of();
    }
}
