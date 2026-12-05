package vn.valoria.land.command;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.RentalResult;
import vn.valoria.land.api.OwnershipResult;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class LandCommand implements TabExecutor {
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;

    public LandCommand(JavaPlugin plugin, ValoriaLandApiImpl api, MessageService messages) {
        this.plugin = plugin;
        this.api = api;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("This command is for players only.");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            player.sendMessage("/land browse | info <id> | rent <id> | renew <id> | buy <id> | list");
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "browse", "list" -> api.getLands(1, 54).thenAcceptAsync(lands ->
                    player.sendMessage("Available lands: " + lands.size()), plugin.getServer().getScheduler().getMainThreadExecutor(plugin));
            case "info" -> {
                if (args.length < 2) return false;
                api.getLand(args[1]).thenAcceptAsync(optional ->
                        player.sendMessage(optional.map(Object::toString).orElse("Land not found")),
                        plugin.getServer().getScheduler().getMainThreadExecutor(plugin));
            }
            case "rent" -> {
                if (args.length < 2) return false;
                api.rent(player.getUniqueId(), args[1]).thenAcceptAsync(result ->
                                messages.send(player, result.messageKey(), Map.of("land_id", args[1])),
                        plugin.getServer().getScheduler().getMainThreadExecutor(plugin));
            }
            case "renew" -> {
                if (args.length < 2) return false;
                api.renew(player.getUniqueId(), args[1], 30).thenAcceptAsync(result ->
                                messages.send(player, result.messageKey()),
                        plugin.getServer().getScheduler().getMainThreadExecutor(plugin));
            }
            case "buy" -> {
                if (args.length < 2) return false;
                api.purchase(player.getUniqueId(), args[1]).thenAcceptAsync(result ->
                                messages.send(player, result.messageKey(), Map.of("land_id", args[1])),
                        plugin.getServer().getScheduler().getMainThreadExecutor(plugin));
            }
            default -> player.sendMessage("Unknown /land command.");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("help", "browse", "info", "rent", "renew", "buy", "list");
        return new ArrayList<>();
    }
}
