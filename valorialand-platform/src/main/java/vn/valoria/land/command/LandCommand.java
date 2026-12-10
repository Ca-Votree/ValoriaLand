package vn.valoria.land.command;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.permission.PermissionNodes;
import vn.valoria.land.util.Sync;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.gui.GuiEngine;

import java.util.ArrayList;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

public final class LandCommand implements TabExecutor {
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;
    private final GuiEngine guiEngine;

    public LandCommand(JavaPlugin plugin, ValoriaLandApiImpl api, MessageService messages, GuiEngine guiEngine) {
        this.plugin = plugin;
        this.api = api;
        this.messages = messages;
        this.guiEngine = guiEngine;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("version")) {
            messages.send(sender, "command.version",
                    Map.of("version", plugin.getDescription().getVersion()));
            return true;
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player_only");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            messages.send(player, "command.help");
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "browse" -> {
                if (!requirePermission(player, PermissionNodes.BROWSE)) return true;
                if (!guiEngine.openMenu(player, "marketplace")) {
                    messages.send(player, "general.error");
                }
            }
            case "list", "mylands" -> {
                if (!requirePermission(player, PermissionNodes.USE)) return true;
                complete(player, api.getPlayerLands(player.getUniqueId()), "List player lands", (target, lands) ->
                        sendLandList(target, lands, "command.list_title"));
            }
            case "info" -> {
                if (!requirePermission(player, PermissionNodes.BROWSE)) return true;
                if (args.length < 2) return usage(player, "/land info <id>");
                complete(player, api.getLand(args[1]), "Look up land", (target, optional) ->
                        optional.ifPresentOrElse(
                                land -> messages.send(target, "command.land_info", Map.of(
                                        "id", land.id(),
                                        "name", land.name(),
                                        "type", land.type(),
                                        "status", land.status().name(),
                                        "area", Long.toString(land.area()),
                                        "rental_price", Double.toString(land.rentalPrice()),
                                        "sale_price", Double.toString(land.salePrice()))),
                                () -> messages.send(target, "general.unknown_land")));
            }
            case "rent" -> {
                if (!requirePermission(player, PermissionNodes.RENT)) return true;
                if (args.length < 2) return usage(player, "/land rent <id>");
                complete(player, api.rent(player.getUniqueId(), args[1]), "Rent land", (target, result) ->
                        messages.send(target, result.messageKey(), Map.of("land_id", args[1])));
            }
            case "renew" -> {
                if (!requirePermission(player, PermissionNodes.RENEW)) return true;
                if (args.length < 2) return usage(player, "/land renew <id>");
                complete(player, api.renew(player.getUniqueId(), args[1], 30), "Renew rental", (target, result) ->
                        messages.send(target, result.messageKey()));
            }
            case "buy" -> {
                if (!requirePermission(player, PermissionNodes.BUY)) return true;
                if (args.length < 2) return usage(player, "/land buy <id>");
                complete(player, api.purchase(player.getUniqueId(), args[1]), "Purchase land", (target, result) ->
                        messages.send(target, result.messageKey(), Map.of("land_id", args[1])));
            }
            case "abandon" -> {
                if (!requirePermission(player, PermissionNodes.USE)) return true;
                if (args.length < 2) return usage(player, "/land abandon <id>");
                complete(player, api.abandon(player.getUniqueId(), args[1]), "Abandon land", (target, result) ->
                        messages.send(target, result.messageKey()));
            }
            case "members" -> {
                if (!requirePermission(player, PermissionNodes.MANAGE)) return true;
                if (args.length > 2) return usage(player, "/land members [land_id]");
                selectManagedLand(player, args.length == 2 ? args[1] : null, "/land members <land_id>",
                        landId -> complete(player, api.getLandMembers(player.getUniqueId(), landId),
                                "List land members", (target, result) -> {
                                    if (!result.authorized()) {
                                        messages.send(target, "land.not_owner");
                                        return;
                                    }
                                    messages.send(target, "members.title", Map.of("land_id", landId));
                                    if (result.members().isEmpty()) {
                                        messages.send(target, "members.empty");
                                        return;
                                    }
                                    result.members().forEach(member -> messages.send(target, "members.entry", Map.of(
                                            "player", displayName(member.playerId()),
                                            "role", member.role())));
                                }));
            }
            case "add", "trust", "remove", "untrust" -> {
                if (!requirePermission(player, PermissionNodes.MANAGE)) return true;
                if (args.length < 2 || args.length > 3) {
                    return usage(player, "/land " + args[0] + " <player> [land_id]");
                }
                Player target = findOnlinePlayer(args[1]);
                String landId = args.length == 3 ? args[2] : null;
                if (target == null && args.length == 3) {
                    landId = args[1];
                    target = findOnlinePlayer(args[2]);
                }
                if (target == null) {
                    messages.send(player, "general.player_not_found");
                    return true;
                }
                Player member = target;
                String action = args[0].toLowerCase(Locale.ROOT);
                boolean remove = action.equals("remove") || action.equals("untrust");
                String role = action.equals("trust") ? "TRUSTED" : "MEMBER";
                runMemberAction(player, member, landId, remove, role, action);
            }
            case "role" -> {
                if (!requirePermission(player, PermissionNodes.MANAGE)) return true;
                if (args.length < 3 || args.length > 4) {
                    return usage(player, "/land role <player> <role> [land_id]");
                }
                Player target = findOnlinePlayer(args[1]);
                String landId = args.length == 4 ? args[3] : null;
                String role = args[2].toUpperCase(Locale.ROOT);
                if (target == null && args.length == 4) {
                    landId = args[1];
                    target = findOnlinePlayer(args[2]);
                    role = args[3].toUpperCase(Locale.ROOT);
                }
                if (target == null) {
                    messages.send(player, "general.player_not_found");
                    return true;
                }
                if (!Set.of("MEMBER", "TRUSTED", "VISITOR").contains(role)) {
                    messages.send(player, "members.invalid_role");
                    return true;
                }
                runMemberAction(player, target, landId, false, role, "role");
            }
            case "transfer" -> {
                if (!requirePermission(player, PermissionNodes.TRANSFER)) return true;
                if (args.length < 2 || args.length > 3) {
                    return usage(player, "/land transfer <player> [land_id]");
                }
                Player target = findOnlinePlayer(args[1]);
                String landId = args.length == 3 ? args[2] : null;
                if (target == null && args.length == 3) {
                    landId = args[1];
                    target = findOnlinePlayer(args[2]);
                }
                if (target == null) {
                    messages.send(player, "general.player_not_found");
                    return true;
                }
                Player recipient = target;
                selectManagedLand(player, landId, "/land transfer <land_id> <player>",
                        selectedLand -> complete(player, api.getLand(selectedLand), "Check land transfer", (owner, optional) ->
                                optional.ifPresentOrElse(land -> {
                                    CompletableFuture<vn.valoria.land.api.TransferResult> transfer =
                                            switch (land.status()) {
                                                case RENTED -> api.transferRental(owner.getUniqueId(),
                                                        recipient.getUniqueId(), selectedLand);
                                                case OWNED -> api.transferOwnership(owner.getUniqueId(),
                                                        recipient.getUniqueId(), selectedLand);
                                                default -> null;
                                            };
                                    if (transfer == null) {
                                        messages.send(owner, "land.unavailable");
                                    } else {
                                        complete(owner, transfer, "Transfer land", (senderPlayer, result) ->
                                                messages.send(senderPlayer, result.messageKey()));
                                    }
                                }, () -> messages.send(owner, "general.unknown_land"))));
            }
            case "language" -> {
                if (!requirePermission(player, PermissionNodes.USE)) return true;
                if (!messages.playerSelectableLanguage()) {
                    messages.send(player, "language.disabled");
                } else if (args.length == 1) {
                    messages.send(player, "language.current", Map.of("language", messages.language(player)));
                    messages.send(player, "language.available",
                            Map.of("languages", String.join(", ", messages.supportedLanguages())));
                } else if (args.length == 2
                        && (args[1].equalsIgnoreCase("default") || args[1].equalsIgnoreCase("reset"))) {
                    messages.resetLanguage(player);
                    messages.send(player, "language.reset", Map.of("language", messages.language(player)));
                } else if (args.length == 2 && messages.setLanguage(player, args[1])) {
                    messages.send(player, "language.changed", Map.of("language", messages.language(player)));
                } else {
                    messages.send(player, "language.invalid",
                            Map.of("languages", String.join(", ", messages.supportedLanguages())));
                }
            }
            default -> messages.send(player, "command.unknown");
        }
        return true;
    }

    private void runMemberAction(Player actor, Player member, String requestedLandId,
                                 boolean remove, String role, String action) {
        selectManagedLand(actor, requestedLandId,
                "/land " + action + " <land_id> <player>",
                landId -> {
                    if (remove) {
                        complete(actor, api.removeLandMember(actor.getUniqueId(), member.getUniqueId(), landId),
                                "Remove land member", (target, result) ->
                                        messages.send(target, result.messageKey(), Map.of("player", member.getName())));
                    } else if (action.equals("role")) {
                        complete(actor, api.updateLandMemberRole(
                                        actor.getUniqueId(), member.getUniqueId(), landId, role),
                                "Update land member role", (target, result) ->
                                        messages.send(target, result.messageKey(),
                                                Map.of("player", member.getName(), "role", role)));
                    } else {
                        complete(actor, api.setLandMember(actor.getUniqueId(), member.getUniqueId(), landId, role),
                                "Set land member", (target, result) ->
                                        messages.send(target, result.messageKey(),
                                                Map.of("player", member.getName(), "role", role)));
                    }
                });
    }

    private void selectManagedLand(Player player, String requestedLandId, String usage,
                                   java.util.function.Consumer<String> action) {
        complete(player, api.getPlayerLands(player.getUniqueId()), "Resolve player land", (target, lands) -> {
            if (requestedLandId != null) {
                Land selected = lands.stream()
                        .filter(land -> land.id().equalsIgnoreCase(requestedLandId))
                        .findFirst().orElse(null);
                if (selected == null) {
                    messages.send(player, "land.not_owner");
                    return;
                }
                action.accept(selected.id());
            } else if (lands.size() == 1) {
                action.accept(lands.get(0).id());
            } else if (lands.isEmpty()) {
                messages.send(target, "command.no_lands");
            } else {
                messages.send(target, "command.select_land", Map.of("usage", usage));
            }
        });
    }

    private String displayName(UUID playerId) {
        String name = Bukkit.getOfflinePlayer(playerId).getName();
        return name == null ? playerId.toString() : name;
    }

    private Player findOnlinePlayer(String name) {
        return plugin.getServer().getOnlinePlayers().stream()
                .filter(player -> player.getName().equalsIgnoreCase(name))
                .findFirst().orElse(null);
    }

    private boolean requirePermission(Player player, String permission) {
        if (player.hasPermission(permission)) return true;
        messages.send(player, "general.no_permission");
        return false;
    }

    private boolean usage(Player player, String usage) {
        messages.send(player, "command.usage", Map.of("usage", usage));
        return true;
    }

    private void sendLandList(Player player, List<Land> lands, String titleKey) {
        messages.send(player, titleKey, Map.of("count", Integer.toString(lands.size())));
        if (lands.isEmpty()) {
            messages.send(player, "command.no_lands");
            return;
        }
        for (Land land : lands) {
            messages.send(player, "command.land_entry", Map.of(
                    "id", land.id(),
                    "name", land.name(),
                    "status", land.status().name()));
        }
    }

    private <T> void complete(Player player, CompletableFuture<T> future, String operation,
                              BiConsumer<Player, T> action) {
        future.whenComplete((result, error) -> Sync.main(plugin, () -> {
            if (!player.isOnline()) return;
            if (error != null) {
                plugin.getLogger().warning(operation + " failed: " + error.getMessage());
                messages.send(player, "general.error");
                return;
            }
            action.accept(player, result);
        }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> suggestions = new ArrayList<>(List.of("help", "version"));
            if (sender.hasPermission(PermissionNodes.BROWSE)) {
                suggestions.addAll(List.of("browse", "info"));
            }
            if (sender.hasPermission(PermissionNodes.USE)) {
                suggestions.addAll(List.of("list", "mylands", "language", "abandon"));
            }
            if (sender.hasPermission(PermissionNodes.RENT)) suggestions.addAll(List.of("rent", "renew"));
            if (sender.hasPermission(PermissionNodes.BUY)) suggestions.add("buy");
            if (sender.hasPermission(PermissionNodes.MANAGE)) {
                suggestions.addAll(List.of("members", "add", "remove", "trust", "untrust", "role"));
            }
            if (sender.hasPermission(PermissionNodes.TRANSFER)) suggestions.add("transfer");
            String prefix = args[0].toLowerCase(Locale.ROOT);
            suggestions.removeIf(suggestion -> !suggestion.startsWith(prefix));
            return suggestions;
        }
        String subcommand = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2 && subcommand.equals("language")) {
            return java.util.stream.Stream.concat(
                    messages.supportedLanguages().stream(), java.util.stream.Stream.of("default"))
                    .toList();
        }
        if (subcommand.equals("role") && args.length == 3 && findOnlinePlayer(args[1]) != null) {
            String prefix = args[2].toUpperCase(Locale.ROOT);
            return List.of("MEMBER", "TRUSTED", "VISITOR").stream()
                    .filter(role -> role.startsWith(prefix))
                    .toList();
        }
        boolean memberCommand = Set.of("add", "remove", "trust", "untrust", "role").contains(subcommand);
        boolean permitted = memberCommand
                ? sender.hasPermission(PermissionNodes.MANAGE)
                : subcommand.equals("transfer") && sender.hasPermission(PermissionNodes.TRANSFER);
        boolean targetArgument = args.length == 2
                || args.length == 3 && memberCommand
                && findOnlinePlayer(args[1]) == null;
        if (targetArgument && permitted) {
            String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
            return plugin.getServer().getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return List.of();
    }
}
