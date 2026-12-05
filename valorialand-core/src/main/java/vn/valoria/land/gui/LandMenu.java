package vn.valoria.land.gui;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.ValoriaLandApiImpl;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public final class LandMenu implements Listener {
    private enum MenuType { BROWSE, DETAIL }
    private record PageData(List<Land> lands, boolean hasNextPage) {}

    private static final class MenuHolder implements InventoryHolder {
        private final MenuType type;
        private final int page;
        private final Land land;
        private final Map<Integer, Land> lands = new HashMap<>();
        private boolean hasNextPage;
        private Inventory inventory;

        private MenuHolder(MenuType type, int page, Land land) {
            this.type = type;
            this.page = page;
            this.land = land;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;
    private final File configFile;
    private volatile YamlConfiguration config;

    public LandMenu(JavaPlugin plugin, ValoriaLandApiImpl api, MessageService messages) {
        this.plugin = plugin;
        this.api = api;
        this.messages = messages;
        this.configFile = new File(plugin.getDataFolder(), "gui/menu.yml");
        reload();
    }

    public void reload() {
        config = YamlConfiguration.loadConfiguration(configFile);
    }

    public void openBrowse(Player player, int page) {
        int previousSlot = config.getInt("browse.previous.slot", 45);
        int nextSlot = config.getInt("browse.next.slot", 53);
        List<Integer> slots = config.getIntegerList("browse.item-slots").stream()
                .filter(slot -> slot >= 0 && slot < browseSize())
                .filter(slot -> slot != previousSlot && slot != nextSlot)
                .distinct()
                .toList();
        if (slots.isEmpty()) {
            plugin.getLogger().warning("GUI browse.item-slots is empty or invalid.");
            messages.send(player, "general.error");
            return;
        }
        int safePage = Math.max(1, page);
        String language = messages.language(player);
        CompletableFuture<PageData> pageFuture = api.getLands(safePage, slots.size())
                .thenCombine(api.getLands(safePage + 1, slots.size()),
                        (lands, nextPage) -> new PageData(lands, !nextPage.isEmpty()));
        complete(player, pageFuture, "Load land menu", pageData -> {
            List<Land> lands = pageData.lands();
            MenuHolder holder = new MenuHolder(MenuType.BROWSE, safePage, null);
            Inventory inventory = createInventory(holder, browseSize(),
                    render(configString("browse.title", language, "<gold>ValoriaLand"),
                            Map.of("page", Integer.toString(safePage))));
            holder.inventory = inventory;
            int visibleCount = Math.min(slots.size(), lands.size());
            for (int i = 0; i < visibleCount; i++) {
                Land land = lands.get(i);
                int slot = slots.get(i);
                holder.lands.put(slot, land);
                inventory.setItem(slot, landItem(land, language));
            }
            if (visibleCount == 0) {
                setConfigured(inventory, "browse.empty", Map.of(), 22,
                        language, Material.PAPER, "<gray>No lands available", List.of());
            }
            if (safePage > 1 && validSlot(previousSlot, inventory.getSize())) {
                inventory.setItem(previousSlot,
                        configuredItem("browse.previous", Map.of("page", Integer.toString(safePage - 1)), language,
                                Material.ARROW, "<yellow>Previous page", List.of()));
            }
            holder.hasNextPage = pageData.hasNextPage();
            if (holder.hasNextPage && validSlot(nextSlot, inventory.getSize())) {
                inventory.setItem(nextSlot,
                        configuredItem("browse.next", Map.of("page", Integer.toString(safePage + 1)), language,
                                Material.ARROW, "<yellow>Next page", List.of()));
            }
            player.openInventory(inventory);
        });
    }

    private void openDetails(Player player, int page, String landId) {
        String language = messages.language(player);
        complete(player, api.getLand(landId), "Load land details", optional -> optional.ifPresentOrElse(
                land -> {
                    MenuHolder holder = new MenuHolder(MenuType.DETAIL, page, land);
                    Inventory inventory = createInventory(holder, detailSize(),
                            render(configString("detail.title", language, "<gold>{name}"), placeholders(land)));
                    holder.inventory = inventory;
                    int landSlot = config.getInt("detail.land-slot", 13);
                    if (validSlot(landSlot, inventory.getSize())) inventory.setItem(landSlot, landItem(land, language));
                    if (land.status() == LandStatus.AVAILABLE) {
                        setConfigured(inventory, "detail.rent", placeholders(land),
                                11, language, Material.EMERALD, "<green>Rent",
                                List.of("<gray>{rental_price}"));
                        setConfigured(inventory, "detail.buy", placeholders(land),
                                15, language, Material.GOLD_INGOT, "<gold>Buy",
                                List.of("<gray>{sale_price}"));
                    }
                    setConfigured(inventory, "detail.back", Map.of(), 18, language, Material.ARROW,
                            "<yellow>Back to lands", List.of());
                    player.openInventory(inventory);
                },
                () -> messages.send(player, "general.unknown_land")));
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() != event.getView().getTopInventory()) return;

        int slot = event.getRawSlot();
        if (holder.type == MenuType.BROWSE) {
            Land clickedLand = holder.lands.get(slot);
            if (clickedLand != null) {
                openDetails(player, holder.page, clickedLand.id());
            } else if (slot == config.getInt("browse.previous.slot", 45) && holder.page > 1) {
                openBrowse(player, holder.page - 1);
            } else if (slot == config.getInt("browse.next.slot", 53) && holder.hasNextPage) {
                openBrowse(player, holder.page + 1);
            }
            return;
        }
        Land land = holder.land;
        if (land == null) return;
        if (slot == config.getInt("detail.back.slot", 18)) {
            openBrowse(player, holder.page);
        } else if (land.status() == LandStatus.AVAILABLE
                && slot == config.getInt("detail.rent.slot", 11)) {
            if (!player.hasPermission("valorialand.rent")) {
                messages.send(player, "general.no_permission");
                return;
            }
            complete(player, api.rent(player.getUniqueId(), land.id()), "Rent land from menu", result -> {
                messages.send(player, result.messageKey(), Map.of("land_id", land.id()));
                if (result.success()) openBrowse(player, holder.page);
            });
        } else if (land.status() == LandStatus.AVAILABLE
                && slot == config.getInt("detail.buy.slot", 15)) {
            if (!player.hasPermission("valorialand.buy")) {
                messages.send(player, "general.no_permission");
                return;
            }
            complete(player, api.purchase(player.getUniqueId(), land.id()), "Buy land from menu", result -> {
                messages.send(player, result.messageKey(), Map.of("land_id", land.id()));
                if (result.success()) openBrowse(player, holder.page);
            });
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    private ItemStack landItem(Land land, String language) {
        String itemPath = switch (land.status()) {
            case AVAILABLE -> "browse.item.available";
            case RENTED -> "browse.item.rented";
            case OWNED -> "browse.item.owned";
            default -> "browse.item.unavailable";
        };
        ConfigurationSection section = config.getConfigurationSection(itemPath);
        if (section == null) itemPath = "browse.item.unavailable";
        return configuredItem(itemPath, placeholders(land), language, Material.GRASS_BLOCK,
                "<yellow>{name}", List.of("<gray>{id}", "<gray>{status}"));
    }

    private Map<String, String> placeholders(Land land) {
        return Map.of(
                "id", land.id(),
                "name", land.name(),
                "type", land.type(),
                "status", land.status().name(),
                "area", Long.toString(land.area()),
                "rental_price", api.formatAmount(land.rentalPrice()),
                "sale_price", api.formatAmount(land.salePrice()));
    }

    private void setConfigured(Inventory inventory, String path, Map<String, String> placeholders,
                               int fallbackSlot, String language, Material material,
                               String name, List<String> lore) {
        int slot = config.getInt(path + ".slot", fallbackSlot);
        if (validSlot(slot, inventory.getSize())) {
            inventory.setItem(slot, configuredItem(path, placeholders, language, material, name, lore));
        }
    }

    private ItemStack configuredItem(String path, Map<String, String> placeholders,
                                     String language,
                                     Material fallbackMaterial, String fallbackName,
                                     List<String> fallbackLore) {
        String materialName = config.getString(path + ".material", fallbackMaterial.name());
        Material material = Material.matchMaterial(materialName == null ? "" : materialName);
        if (material == null) {
            plugin.getLogger().warning("Invalid material in GUI config at " + path + ".material: " + materialName);
            material = fallbackMaterial;
        }
        String name = configString(path + ".name", language, fallbackName);
        List<String> lore = configList(path + ".lore", language, fallbackLore);
        if (lore.isEmpty()) lore = fallbackLore;
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(MiniMessage.miniMessage().deserialize(render(name, placeholders)));
        List<net.kyori.adventure.text.Component> renderedLore = new ArrayList<>();
        for (String line : lore) {
            renderedLore.add(MiniMessage.miniMessage().deserialize(render(line, placeholders)));
        }
        meta.lore(renderedLore);
        item.setItemMeta(meta);
        return item;
    }

    private String configString(String path, String language, String fallback) {
        String localized = config.getString("localized." + language + "." + path);
        return localized == null ? config.getString(path, fallback) : localized;
    }

    private List<String> configList(String path, String language, List<String> fallback) {
        String localizedPath = "localized." + language + "." + path;
        if (config.contains(localizedPath)) return config.getStringList(localizedPath);
        List<String> configured = config.getStringList(path);
        return configured.isEmpty() ? fallback : configured;
    }

    private String render(String template, Map<String, String> placeholders) {
        String result = template;
        for (Map.Entry<String, String> placeholder : placeholders.entrySet()) {
            result = result.replace("{" + placeholder.getKey() + "}", placeholder.getValue());
        }
        return result;
    }

    private Inventory createInventory(MenuHolder holder, int size, String title) {
        Inventory inventory = Bukkit.createInventory(holder, size,
                MiniMessage.miniMessage().deserialize(title));
        holder.inventory = inventory;
        return inventory;
    }

    private int browseSize() {
        return validSize(config.getInt("browse.size", 54), 54);
    }

    private int detailSize() {
        return validSize(config.getInt("detail.size", 27), 27);
    }

    private int validSize(int size, int fallback) {
        return size >= 9 && size <= 54 && size % 9 == 0 ? size : fallback;
    }

    private boolean validSlot(int slot, int size) {
        return slot >= 0 && slot < size;
    }

    private <T> void complete(Player player, CompletableFuture<T> future,
                              String operation, Consumer<T> action) {
        future.whenCompleteAsync((result, error) -> {
            if (!player.isOnline()) return;
            if (error != null) {
                plugin.getLogger().warning(operation + " failed: " + error.getMessage());
                messages.send(player, "general.error");
                return;
            }
            action.accept(result);
        }, plugin.getServer().getScheduler().getMainThreadExecutor(plugin));
    }
}
