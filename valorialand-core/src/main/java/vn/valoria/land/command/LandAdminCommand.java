package vn.valoria.land.command;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.TransferResult;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.geometry.RectangleGeometry;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.LandAdminService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.gui.LandMenu;
import vn.valoria.land.listener.LandVisitListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public final class LandAdminCommand implements TabExecutor {
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;
    private final ConfigManager configManager;
    private final LandAdminService adminService;
    private final LandMenu landMenu;
    private final LandVisitListener landVisitListener;
    private final Map<UUID, Location> firstPositions = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Location> secondPositions = new java.util.concurrent.ConcurrentHashMap<>();

    public LandAdminCommand(JavaPlugin plugin, ValoriaLandApiImpl api, MessageService messages,
                            ConfigManager configManager, LandAdminService adminService,
                            LandMenu landMenu, LandVisitListener landVisitListener) {
        this.plugin = plugin;
        this.api = api;
        this.messages = messages;
        this.configManager = configManager;
        this.adminService = adminService;
        this.landMenu = landMenu;
        this.landVisitListener = landVisitListener;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("valorialand.admin")) {
            messages.send(sender, "general.no_permission");
            return true;
        }
        if (args.length == 0) {
            messages.send(sender, "admin.help");
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "pos1", "pos2" -> setPosition(sender, subcommand);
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
            case "force-expire" -> forceExpire(sender, args);
            case "unlock" -> unlock(sender, args);
            case "reset" -> reset(sender, args);
            case "transfer" -> transfer(sender, args);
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
        Map<UUID, Location> positions = point.equals("pos1") ? firstPositions : secondPositions;
        positions.put(player.getUniqueId(), position);
        messages.send(player, point.equals("pos1") ? "admin.pos1_set" : "admin.pos2_set",
                Map.of("world", position.getWorld().getName(),
                        "x", Integer.toString(position.getBlockX()),
                        "y", Integer.toString(position.getBlockY()),
                        "z", Integer.toString(position.getBlockZ())));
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
        Location first = firstPositions.get(player.getUniqueId());
        Location second = secondPositions.get(player.getUniqueId());
        if (first == null || second == null) {
            messages.send(player, "admin.select_corners");
            return;
        }
        if (!first.getWorld().equals(second.getWorld())) {
            messages.send(player, "admin.corners_different_worlds");
            return;
        }
        RectangleGeometry geometry = new RectangleGeometry(
                first.getWorld().getName(),
                Math.min(first.getBlockX(), second.getBlockX()),
                Math.max(first.getBlockX(), second.getBlockX()),
                Math.min(first.getBlockY(), second.getBlockY()),
                Math.max(first.getBlockY(), second.getBlockY()),
                Math.min(first.getBlockZ(), second.getBlockZ()),
                Math.max(first.getBlockZ(), second.getBlockZ()));
        complete(sender, adminService.create(args[1], first.getWorld().getUID(), geometry),
                "Create land", result -> {
                    messages.send(sender, result.messageKey(), Map.of("id", args[1]));
                    if (result.success()) {
                        firstPositions.remove(player.getUniqueId());
                        secondPositions.remove(player.getUniqueId());
                    }
                });
    }

    private void delete(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin delete <id>")) return;
        complete(sender, adminService.delete(args[1]), "Delete land",
                result -> messages.send(sender, result.messageKey(), Map.of("id", args[1])));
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

    private void reload(CommandSender sender) {
        if (!configManager.load()) {
            messages.send(sender, "admin.reload_failed");
            return;
        }
        messages.reload();
        api.getLandTypeAPI().reload();
        api.reloadEconomy();
        landMenu.reload();
        landVisitListener.refresh();
        messages.send(sender, "general.reload_success");
    }

    private void forceExpire(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin force-expire <id>")) return;
        complete(sender, adminService.forceExpire(args[1]), "Force expire rental",
                result -> messages.send(sender, result.messageKey(), Map.of("id", args[1])));
    }

    private void unlock(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin unlock <id>")) return;
        complete(sender, adminService.unlock(args[1]), "Unlock land",
                result -> messages.send(sender, result.messageKey(), Map.of("id", args[1])));
    }

    private void reset(CommandSender sender, String[] args) {
        if (!hasLandId(sender, args, "/landadmin reset <id>")) return;
        complete(sender, adminService.reset(args[1]), "Reset land",
                result -> messages.send(sender, result.messageKey(), Map.of("id", args[1])));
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
        complete(sender, api.getLand(args[1]), "Check land transfer", optional ->
                optional.ifPresentOrElse(land -> {
                    switch (land.status()) {
                        case RENTED -> complete(sender, api.getRental(land.id()), "Find active rental",
                                rental -> rental.ifPresentOrElse(active -> complete(sender,
                                                api.transferRental(active.tenant(), target.getUniqueId(), land.id()),
                                                "Transfer rental", result -> messages.send(sender, result.messageKey())),
                                        () -> messages.send(sender, "admin.transfer_unavailable")));
                        case OWNED -> complete(sender, api.getOwnership(land.id()), "Find active owner",
                                ownership -> ownership.ifPresentOrElse(active -> complete(sender,
                                                api.transferOwnership(active.owner(), target.getUniqueId(), land.id()),
                                                "Transfer ownership", result -> messages.send(sender, result.messageKey())),
                                        () -> messages.send(sender, "admin.transfer_unavailable")));
                        default -> messages.send(sender, "admin.transfer_unavailable");
                    }
                }, () -> messages.send(sender, "general.unknown_land")));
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
        future.whenCompleteAsync((result, error) -> {
            if (error != null) {
                plugin.getLogger().warning(operation + " failed: " + error.getMessage());
                messages.send(sender, "general.error");
                return;
            }
            action.accept(result);
        }, plugin.getServer().getScheduler().getMainThreadExecutor(plugin));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("valorialand.admin")) return List.of();
        if (args.length == 1) {
            List<String> commands = new ArrayList<>(List.of(
                    "create", "delete", "edit", "setprice", "setduration", "setdeposit", "settype",
                    "enable", "disable", "info", "list", "reload", "force-expire", "unlock", "reset",
                    "transfer", "pos1", "pos2"));
            String prefix = args[0].toLowerCase(Locale.ROOT);
            commands.removeIf(value -> !value.startsWith(prefix));
            return commands;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("settype")) {
            return api.getLandTypeAPI().getTypes().stream()
                    .filter(type -> type.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .toList();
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
