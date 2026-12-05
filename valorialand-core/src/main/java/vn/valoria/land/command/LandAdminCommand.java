package vn.valoria.land.command;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;

import java.util.List;

public final class LandAdminCommand implements TabExecutor {
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;
    private final ConfigManager configManager;

    public LandAdminCommand(JavaPlugin plugin, ValoriaLandApiImpl api, MessageService messages, ConfigManager configManager) {
        this.plugin = plugin;
        this.api = api;
        this.messages = messages;
        this.configManager = configManager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("valorialand.admin")) {
            sender.sendMessage("You do not have permission.");
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage("/landadmin create|delete|info|list|reload|force-expire|unlock");
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            if (configManager.load()) {
                messages.reload();
                api.getLandTypeAPI().reload();
                sender.sendMessage("ValoriaLand configuration reloaded.");
            } else {
                sender.sendMessage("Configuration reload rejected.");
            }
            return true;
        }
        sender.sendMessage("Land administration action is available via the Public API.");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return args.length == 1
                ? List.of("create", "delete", "edit", "info", "list", "reload", "force-expire", "unlock", "reset")
                : List.of();
    }
}
