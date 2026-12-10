package vn.valoria.land.gui;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.LandRole;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.api.model.LandTransfer;
import vn.valoria.land.api.model.Transaction;
import vn.valoria.land.gui.action.GuiAction;
import vn.valoria.land.gui.config.GuiConfigLoader;
import vn.valoria.land.gui.config.MenuDefinition;
import vn.valoria.land.gui.expr.ExpressionEngine;
import vn.valoria.land.gui.item.ItemResolver;
import vn.valoria.land.gui.item.MenuItemDefinition;
import vn.valoria.land.gui.spi.CustomGuiAdapter;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.service.LandAdminService;
import vn.valoria.land.service.ValoriaLandApiImpl;
import vn.valoria.land.util.Sync;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.logging.Level;

/**
 * Full ValoriaLand GUI Customization Engine supporting templates, components, expressions,
 * state variants, collections, custom adapters with Chest fallback, and anti-dupe safety.
 */
public final class GuiEngine implements Listener {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private static final List<String> BUNDLED_GUI_FILES = List.of(
            "gui/_global.yml",
            "gui/_templates/base.yml",
            "gui/_components/navigation.yml",
            "gui/main.yml",
            "gui/marketplace.yml",
            "gui/land-browser.yml",
            "gui/land-detail.yml",
            "gui/my-lands.yml",
            "gui/transfer.yml",
            "gui/members.yml",
            "gui/permissions.yml",
            "gui/block-rules.yml",
            "gui/admin-dashboard.yml",
            "gui/admin-editor.yml",
            "gui/admin-transactions.yml",
            "gui/language.yml",
            "gui/confirmation.yml"
    );

    public static final class SessionHolder implements InventoryHolder {
        final String menuId;
        int page = 1;
        int maxPage = 1;
        String selectedLandId;
        String statusFilter = "ALL";
        String typeFilter = "ALL";
        String sortMode = "NAME_ASC";
        final Map<String, String> variables = new ConcurrentHashMap<>();
        final Map<Integer, CollectionEntry> collectionSlots = new HashMap<>();
        final Map<Integer, MenuItemDefinition> staticSlots = new HashMap<>();
        List<GuiAction> pendingConfirmActions = List.of();
        List<Transaction> transactions = List.of();
        List<String> blockRulePatterns = List.of();
        Inventory inventory;
        BukkitTask updateTask;

        SessionHolder(String menuId) {
            this.menuId = menuId;
        }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    private record CollectionEntry(String id, Land land, LandTransfer transfer, Transaction transaction,
                                   String landType, String memberUuid, String memberRole,
                                   String blockRulePattern, String label) {}

    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final LandAdminService adminService;
    private final MessageService messages;
    private final GuiConfigLoader loader = new GuiConfigLoader();
    private final ItemResolver itemResolver;
    private final Map<UUID, Long> clickCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, SessionHolder> activeSessions = new ConcurrentHashMap<>();
    private volatile GuiConfigLoader.RegistrySnapshot snapshot;
    private volatile CustomGuiAdapter customGuiAdapter;
    private volatile BiConsumer<Player, String> chatPatternCaptureHandler;
    private volatile BiConsumer<Player, String> borderPreviewHandler;
    private volatile BiConsumer<Player, String> teleportHandler;
    private volatile BiConsumer<Player, String> createLandHandler;

    public GuiEngine(JavaPlugin plugin, ValoriaLandApiImpl api, LandAdminService adminService, MessageService messages) {
        this.plugin = plugin;
        this.api = api;
        this.adminService = adminService;
        this.messages = messages;
        this.itemResolver = new ItemResolver(plugin.getLogger());
        this.itemResolver.setCustomItemAvailable(spec -> api.getCustomContentAPI() != null
                && api.getCustomContentAPI().findBlockKey(spec).isPresent());
        ensureDefaultGuiFiles();
        reload();
    }

    public void setCustomGuiAdapter(CustomGuiAdapter adapter) {
        this.customGuiAdapter = adapter;
    }

    public void setBorderPreviewHandler(BiConsumer<Player, String> handler) {
        this.borderPreviewHandler = handler;
    }

    public void setTeleportHandler(BiConsumer<Player, String> handler) {
        this.teleportHandler = handler;
    }

    public void setCreateLandHandler(BiConsumer<Player, String> handler) {
        this.createLandHandler = handler;
    }

    public void setChatPatternCaptureHandler(BiConsumer<Player, String> handler) {
        this.chatPatternCaptureHandler = handler;
    }

    public void ensureDefaultGuiFiles() {
        Path dataRoot = plugin.getDataFolder().toPath();
        for (String rel : BUNDLED_GUI_FILES) {
            Path target = dataRoot.resolve(rel);
            if (!Files.exists(target)) {
                try (InputStream in = plugin.getResource(rel)) {
                    if (in != null) {
                        Files.createDirectories(target.getParent());
                        Files.copy(in, target);
                    }
                } catch (IOException ignored) {}
            }
        }
    }

    public int exportDefaults() {
        Path defaultsDir = plugin.getDataFolder().toPath().resolve("gui/_defaults");
        int count = 0;
        for (String rel : BUNDLED_GUI_FILES) {
            String stripped = rel.startsWith("gui/") ? rel.substring(4) : rel;
            Path target = defaultsDir.resolve(stripped);
            try (InputStream in = plugin.getResource(rel)) {
                if (in != null) {
                    Files.createDirectories(target.getParent());
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    count++;
                }
            } catch (IOException ignored) {}
        }
        return count;
    }

    public GuiConfigLoader.ValidationReport validate() {
        return loader.loadFromDirectory(plugin.getDataFolder().toPath().resolve("gui")).report();
    }

    public GuiConfigLoader.ValidationReport reload() {
        GuiConfigLoader.RegistrySnapshot candidate = loader.loadFromDirectory(
                plugin.getDataFolder().toPath().resolve("gui"));
        candidate.report().warnings().forEach(w -> plugin.getLogger().warning("[GUI] " + w));
        if (!candidate.report().isValid()) {
            candidate.report().errors().forEach(e -> plugin.getLogger().severe("[GUI] " + e));
            if (this.snapshot == null) {
                this.snapshot = candidate;
            }
            return candidate.report();
        }
        this.snapshot = candidate;
        itemResolver.setGlobalFallback(candidate.global().fallbackItem());
        itemResolver.invalidateCache();

        // Handle open sessions safely
        String reloadAction = candidate.global().reloadAction();
        for (Map.Entry<UUID, SessionHolder> entry : activeSessions.entrySet()) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null || !p.isOnline()) continue;
            if ("CLOSE".equalsIgnoreCase(reloadAction)) {
                p.closeInventory();
            } else {
                renderIntoSession(p, entry.getValue());
            }
        }
        return candidate.report();
    }

    public Set<String> menuIds() {
        return snapshot == null ? Set.of() : snapshot.menus().keySet();
    }

    public boolean openMenu(Player player, String menuId) {
        return openMenu(player, menuId, null);
    }

    public boolean openMenu(Player player, String menuId, String landId) {
        if (snapshot == null) return false;
        MenuDefinition menu = snapshot.menus().get(menuId.toLowerCase(Locale.ROOT));
        if (menu == null) return false;
        SessionHolder session = new SessionHolder(menu.id());
        session.selectedLandId = landId;
        if (menu.collection() != null) {
            if (!menu.collection().defaultStatusFilter().isEmpty()) {
                session.statusFilter = menu.collection().defaultStatusFilter().get(0);
            }
            session.typeFilter = menu.collection().defaultTypeFilter();
            session.sortMode = menu.collection().defaultSort();
        }
        ExpressionEngine.EvalContext ctx = buildContext(player, session, null);
        if (menu.openRequirement() != null && !menu.openRequirement().evaluate(ctx)) {
            messages.send(player, "general.no_permission");
            return false;
        }
        renderIntoSession(player, session);
        api.economyService().refreshBalance(player.getUniqueId()).whenComplete((balance, error) ->
                Sync.main(plugin, () -> {
                    if (error != null) {
                        plugin.getLogger().fine("Could not refresh GUI balance for " + player.getUniqueId()
                                + ": " + error.getMessage());
                    }
                    if (player.isOnline() && activeSessions.get(player.getUniqueId()) == session
                            && player.getOpenInventory().getTopInventory() == session.inventory) {
                        renderIntoSession(player, session);
                    }
                }));
        if (isTransactionCollection(menu)) {
            loadRecentTransactions(player, session);
        }
        if (isBlockRulesCollection(menu)) loadBlockRulePatterns(player, session);
        executeActions(player, session, null, menu.openActions());
        return true;
    }

    private boolean isTransactionCollection(MenuDefinition menu) {
        return menu.collection() != null && "TRANSACTIONS".equalsIgnoreCase(menu.collection().source());
    }

    private boolean isBlockRulesCollection(MenuDefinition menu) {
        return menu.collection() != null && "BLOCK_RULES".equalsIgnoreCase(menu.collection().source());
    }

    private void loadBlockRulePatterns(Player player, SessionHolder session) {
        if (session.selectedLandId == null) {
            session.blockRulePatterns = List.of();
            renderIntoSession(player, session);
            return;
        }
        api.getLandBlockRulePatterns(session.selectedLandId).whenComplete((patterns, error) -> Sync.main(plugin, () -> {
            if (error != null) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not load block-rule patterns for land " + session.selectedLandId, error);
                messages.send(player, "general.error");
                return;
            }
            if (!player.isOnline() || activeSessions.get(player.getUniqueId()) != session
                    || player.getOpenInventory().getTopInventory() != session.inventory) return;
            session.blockRulePatterns = patterns;
            renderIntoSession(player, session);
        }));
    }

    private void loadRecentTransactions(Player player, SessionHolder session) {
        api.getRecentTransactions(54).whenComplete((transactions, error) -> Sync.main(plugin, () -> {
            if (error != null) {
                plugin.getLogger().log(Level.WARNING, "Could not load GUI transaction collection", error);
                if (player.isOnline() && activeSessions.get(player.getUniqueId()) == session) {
                    messages.send(player, "general.error");
                }
                return;
            }
            if (!player.isOnline()
                    || activeSessions.get(player.getUniqueId()) != session
                    || player.getOpenInventory().getTopInventory() != session.inventory) {
                return;
            }
            session.transactions = transactions;
            renderIntoSession(player, session);
        }));
    }

    private void renderIntoSession(Player player, SessionHolder session) {
        MenuDefinition menu = snapshot.menus().get(session.menuId.toLowerCase(Locale.ROOT));
        if (menu == null) return;

        Land selectedLand = session.selectedLandId == null ? null
                : api.getCachedLand(session.selectedLandId).orElse(null);

        List<CollectionEntry> entries = menu.collection() == null
                ? List.of()
                : buildCollection(player, session, menu.collection());
        int pageSize = menu.collection() == null || menu.collection().slots().isEmpty()
                ? 1 : menu.collection().slots().size();
        session.maxPage = Math.max(1, (int) Math.ceil((double) entries.size() / pageSize));
        session.page = Math.min(Math.max(1, session.page), session.maxPage);

        boolean bedrock = isBedrockMode(player);
        String rawTitle = bedrock ? menu.bedrockTitle() : menu.title();
        if (selectedLand != null && menu.titleStates().containsKey(selectedLand.status().name())) {
            rawTitle = menu.titleStates().get(selectedLand.status().name());
        }
        rawTitle = resolveMessageKey(player, rawTitle);
        Map<String, String> titlePlaceholders = landPlaceholders(selectedLand, session);
        for (Map.Entry<String, String> e : titlePlaceholders.entrySet()) {
            rawTitle = rawTitle.replace("{" + e.getKey() + "}", e.getValue());
        }
        if ("CUSTOM".equalsIgnoreCase(menu.guiType()) && customGuiAdapter != null && customGuiAdapter.isReady()) {
            rawTitle = customGuiAdapter.transformTitle(player, rawTitle, menu.titleFont());
        }

        int size = menu.rows() * 9;
        Inventory inv = session.inventory;
        boolean needOpen = false;
        if (inv == null || inv.getSize() != size) {
            inv = Bukkit.createInventory(session, size, MM.deserialize(rawTitle));
            session.inventory = inv;
            needOpen = true;
        } else {
            inv.clear();
        }
        session.collectionSlots.clear();
        session.staticSlots.clear();

        // Static items ordered by priority ascending so higher priority overwrites
        List<MenuItemDefinition> staticItems = new ArrayList<>(menu.items().values());
        staticItems.sort(Comparator.comparingInt(MenuItemDefinition::priority));
        ExpressionEngine.EvalContext baseCtx = buildContext(player, session, selectedLand);

        for (MenuItemDefinition item : staticItems) {
            if (menu.collection() != null && item.id().equals(menu.collection().entryItemId())) continue;
            if (item.viewRequirement() != null && !item.viewRequirement().evaluate(baseCtx)) continue;
            MenuItemDefinition.StateVariant variant = pickVariant(item, selectedLand, player, session, baseCtx);
            ItemStack stack = itemResolver.resolve(
                    "gui/" + menu.id() + ".yml -> items." + item.id(),
                    item, variant, titlePlaceholders, baseCtx,
                    s -> resolveMessageKey(player, s), bedrock);
            for (int slot : item.slots()) {
                if (slot >= 0 && slot < size) {
                    inv.setItem(slot, stack);
                    session.staticSlots.put(slot, item);
                }
            }
        }

        // Collection items
        if (menu.collection() != null && !menu.collection().slots().isEmpty()) {
            MenuItemDefinition entryTemplate = menu.items().get(menu.collection().entryItemId());
            int start = (session.page - 1) * pageSize;
            for (int i = 0; i < pageSize && (start + i) < entries.size(); i++) {
                int slot = menu.collection().slots().get(i);
                CollectionEntry entry = entries.get(start + i);
                session.collectionSlots.put(slot, entry);
                if (entryTemplate != null) {
                    Land entryLand = entry.land();
                    ExpressionEngine.EvalContext entryCtx = buildContext(player, session, entryLand);
                    MenuItemDefinition.StateVariant variant = pickVariant(entryTemplate, entryLand, player, session, entryCtx);
                    Map<String, String> ph = entryPlaceholders(entry, session);
                    ItemStack stack = itemResolver.resolve(
                            "gui/" + menu.id() + ".yml -> collection." + entryTemplate.id(),
                            entryTemplate, variant, ph, entryCtx,
                            s -> resolveMessageKey(player, s), bedrock);
                    inv.setItem(slot, stack);
                }
            }
        }

        activeSessions.put(player.getUniqueId(), session);
        if (needOpen || player.getOpenInventory().getTopInventory() != inv) {
            player.openInventory(inv);
            if ("CUSTOM".equalsIgnoreCase(menu.guiType()) && customGuiAdapter != null && customGuiAdapter.isReady()) {
                customGuiAdapter.onOpen(player, inv, menu.id());
            }
        }

        if (menu.updateIntervalTicks() >= 10 && session.updateTask == null) {
            session.updateTask = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
                if (!player.isOnline() || player.getOpenInventory().getTopInventory() != session.inventory) {
                    cancelUpdateTask(session);
                    return;
                }
                renderIntoSession(player, session);
            }, menu.updateIntervalTicks(), menu.updateIntervalTicks());
        }
    }

    private MenuItemDefinition.StateVariant pickVariant(
            MenuItemDefinition item, Land land, Player player, SessionHolder session, ExpressionEngine.EvalContext ctx) {
        if ("land-slot".equals(item.itemType()) && land != null) {
            MenuItemDefinition.StateVariant st = item.states().get(land.status().name());
            if (st != null) return st;
            MenuItemDefinition.StateVariant def = item.states().get("default");
            if (def != null) return def;
        }
        if ("toggle".equals(item.itemType())) {
            if (item.clickRequirement() != null && !item.clickRequirement().evaluate(ctx) && item.states().containsKey("locked")) {
                return item.states().get("locked");
            }
            boolean on = resolveToggleState(item.bind(), player, session);
            MenuItemDefinition.StateVariant st = item.states().get(on ? "on" : "off");
            if (st != null) return st;
        }
        if ("cycle".equals(item.itemType())) {
            String val = session.statusFilter;
            if (item.states().containsKey(val)) return item.states().get(val);
        }
        return item.primary();
    }

    private boolean resolveToggleState(String bind, Player player, SessionHolder session) {
        if (bind == null || bind.isBlank()) return false;
        if ("blockrules.audit".equals(bind)) return api.blockRulesService().isAuditMode();
        if (bind.startsWith("var.")) return "true".equalsIgnoreCase(session.variables.get(bind.substring(4)));
        return false;
    }

    private List<CollectionEntry> buildCollection(Player player, SessionHolder session, MenuDefinition.CollectionDefinition col) {
        List<CollectionEntry> list = new ArrayList<>();
        switch (col.source()) {
            case "LANDS" -> {
                for (Land land : api.cachedLands()) {
                    if (land.status() == LandStatus.DISABLED && !player.hasPermission("valorialand.admin")) continue;
                    if (!"ALL".equalsIgnoreCase(session.statusFilter)
                            && !land.status().name().equalsIgnoreCase(session.statusFilter)) continue;
                    if (!"ALL".equalsIgnoreCase(session.typeFilter)
                            && !land.type().equalsIgnoreCase(session.typeFilter)) continue;
                    list.add(new CollectionEntry(land.id(), land, null, null, land.type(), null, null, null, land.name()));
                }
            }
            case "MY_LANDS", "MY_RENTALS", "MY_OWNERSHIPS" -> {
                for (Land land : api.cachedLands()) {
                    Optional<UUID> holder = api.getCachedHolder(land.id());
                    if (holder.isEmpty() || !holder.get().equals(player.getUniqueId())) continue;
                    if ("MY_RENTALS".equals(col.source()) && land.status() != LandStatus.RENTED) continue;
                    if ("MY_OWNERSHIPS".equals(col.source()) && land.status() != LandStatus.OWNED) continue;
                    list.add(new CollectionEntry(land.id(), land, null, null, land.type(), null, null, null, land.name()));
                }
            }
            case "LAND_TYPES" -> {
                for (String type : api.getLandTypeAPI().getTypes()) {
                    list.add(new CollectionEntry(type, null, null, null, type, null, null, null, type));
                }
            }
            case "TRANSFER_REQUESTS" -> {
                List<LandTransfer> transfers = api.getIncomingTransfers(player.getUniqueId()).getNow(List.of());
                for (LandTransfer tr : transfers) {
                    Land land = api.getCachedLand(tr.landId()).orElse(null);
                    list.add(new CollectionEntry(tr.id().toString(), land, tr, null, null, null, null, null, tr.landId()));
                }
            }
            case "TRANSACTIONS" -> {
                for (Transaction tx : session.transactions) {
                    list.add(new CollectionEntry(tx.id().toString(), null, null, tx, null, null, null, null, tx.type()));
                }
            }
            case "PLAYERS" -> Bukkit.getOnlinePlayers().stream()
                    .sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                    .forEach(target -> list.add(new CollectionEntry(target.getUniqueId().toString(),
                            null, null, null, null, target.getUniqueId().toString(), null, null, target.getName())));
            case "BLOCK_RULES" -> session.blockRulePatterns.forEach(pattern ->
                    list.add(new CollectionEntry(pattern, null, null, null, null, null, null, pattern, pattern)));
            default -> {}
        }

        Comparator<CollectionEntry> cmp = switch (session.sortMode) {
            case "PRICE_ASC" -> Comparator.comparingDouble(e -> e.land() == null ? 0.0 : e.land().rentalPrice());
            case "PRICE_DESC" -> Comparator.comparingDouble((CollectionEntry e) -> e.land() == null ? 0.0 : e.land().rentalPrice()).reversed();
            case "AREA_DESC" -> Comparator.comparingLong((CollectionEntry e) -> e.land() == null ? 0L : e.land().area()).reversed();
            case "STATUS" -> Comparator.comparing(e -> e.land() == null ? "" : e.land().status().name());
            default -> Comparator.comparing(CollectionEntry::id);
        };
        list.sort(cmp);
        return list;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof SessionHolder session)) return;
        event.setCancelled(true); // cancel ALL click/shift/hotkey/double-click collect
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;

        // Click rate limit (anti-dupe / anti-spam)
        long now = System.currentTimeMillis();
        Long last = clickCooldowns.get(player.getUniqueId());
        if (last != null && (now - last) < 150L) return;
        clickCooldowns.put(player.getUniqueId(), now);

        int slot = event.getRawSlot();
        String clickKey = mapClickType(event.getClick());
        MenuDefinition menu = snapshot.menus().get(session.menuId.toLowerCase(Locale.ROOT));
        if (menu == null) return;

        MenuItemDefinition staticItem = session.staticSlots.get(slot);
        if (staticItem != null) {
            Land land = session.selectedLandId == null ? null
                    : api.getCachedLand(session.selectedLandId).orElse(null);
            ExpressionEngine.EvalContext ctx = buildContext(player, session, land);
            if (staticItem.clickRequirement() != null && !staticItem.clickRequirement().evaluate(ctx)) {
                executeActions(player, session, land, staticItem.clickDenyActions());
                return;
            }
            List<GuiAction> actions = resolveClickActions(staticItem.actionsByClick(), clickKey);
            executeActions(player, session, land, actions);
            return;
        }

        CollectionEntry entry = session.collectionSlots.get(slot);
        if (entry != null && menu.collection() != null) {
            if (entry.land() != null) session.selectedLandId = entry.land().id();
            if (entry.transfer() != null) session.variables.put("transfer_id", entry.transfer().id().toString());
            if (entry.landType() != null) session.typeFilter = entry.landType();
            if (entry.memberUuid() != null) session.variables.put("player_uuid", entry.memberUuid());
            if (entry.blockRulePattern() != null) {
                session.variables.put("block_rule_pattern", entry.blockRulePattern());
            }
            List<GuiAction> actions = resolveClickActions(menu.collection().actionsByClick(), clickKey);
            executeActions(player, session, entry.land(), actions);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof SessionHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof SessionHolder session)) return;
        cancelUpdateTask(session);
        if (event.getPlayer() instanceof Player player) {
            activeSessions.remove(player.getUniqueId());
            MenuDefinition menu = snapshot == null ? null : snapshot.menus().get(session.menuId.toLowerCase(Locale.ROOT));
            if (menu != null && !menu.closeActions().isEmpty()) {
                executeActions(player, session, null, menu.closeActions());
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        SessionHolder session = activeSessions.remove(event.getPlayer().getUniqueId());
        if (session != null) cancelUpdateTask(session);
        clickCooldowns.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player p = event.getEntity();
        if (p.getOpenInventory().getTopInventory().getHolder() instanceof SessionHolder session) {
            cancelUpdateTask(session);
            p.closeInventory();
        }
    }

    private void cancelUpdateTask(SessionHolder session) {
        if (session.updateTask != null) {
            session.updateTask.cancel();
            session.updateTask = null;
        }
    }

    private List<GuiAction> resolveClickActions(Map<String, List<GuiAction>> map, String clickKey) {
        List<GuiAction> actions = map.get(clickKey);
        if (actions != null && !actions.isEmpty()) return actions;
        return map.getOrDefault("left", List.of());
    }

    private void executeActions(Player player, SessionHolder session, Land land, List<GuiAction> actions) {
        if (actions == null || actions.isEmpty()) return;
        for (GuiAction action : actions) {
            if (action.requirement() != null && !action.requirement().isBlank()) {
                boolean passed = ExpressionEngine.compile(action.requirement())
                        .evaluate(buildContext(player, session, land));
                executeActions(player, session, land, passed ? action.thenActions() : action.elseActions());
                if (!action.thenActions().isEmpty() || !action.elseActions().isEmpty()) continue;
                if (!passed) continue;
            }
            if (action.type() == GuiAction.Type.DELAY) {
                int ticks = Math.min(Math.max(1, action.paramInt("ticks", 20)), 200);
                plugin.getServer().getScheduler().runTaskLater(plugin,
                        () -> executeActions(player, session, land, action.thenActions()), ticks);
                continue;
            }
            runSingleAction(player, session, land, action);
        }
    }

    private void runSingleAction(Player player, SessionHolder session, Land land, GuiAction action) {
        String targetLandId = action.param("land",
                land != null ? land.id() : (session.selectedLandId != null ? session.selectedLandId : ""));
        switch (action.type()) {
            case OPEN_MENU -> openMenu(player, action.param("menu", "main"), targetLandId.isEmpty() ? null : targetLandId);
            case CLOSE_MENU -> player.closeInventory();
            case NEXT_PAGE -> { if (session.page < session.maxPage) { session.page++; renderIntoSession(player, session); } }
            case PREVIOUS_PAGE -> { if (session.page > 1) { session.page--; renderIntoSession(player, session); } }
            case REFRESH_MENU -> {
                MenuDefinition menu = snapshot.menus().get(session.menuId.toLowerCase(Locale.ROOT));
                if (menu != null && isTransactionCollection(menu)) {
                    loadRecentTransactions(player, session);
                } else if (menu != null && isBlockRulesCollection(menu)) {
                    loadBlockRulePatterns(player, session);
                } else {
                    renderIntoSession(player, session);
                }
            }
            case OPEN_CONFIRMATION -> {
                MenuDefinition confirmMenu = snapshot.menus().get("confirmation");
                if (confirmMenu != null) {
                    SessionHolder cs = new SessionHolder("confirmation");
                    cs.selectedLandId = targetLandId;
                    cs.pendingConfirmActions = action.thenActions();
                    renderIntoSession(player, cs);
                }
            }
            case SEND_MESSAGE -> messages.send(player, action.param("message", "general.success"),
                    landPlaceholders(land, session));
            case SEND_ACTIONBAR -> player.sendActionBar(MM.deserialize(
                    resolveMessageKey(player, action.param("message", ""))));
            case SEND_TITLE -> player.showTitle(net.kyori.adventure.title.Title.title(
                    MM.deserialize(resolveMessageKey(player, action.param("title", ""))),
                    MM.deserialize(resolveMessageKey(player, action.param("subtitle", "")))));
            case PLAY_SOUND -> {
                try {
                    Sound sound = Sound.valueOf(action.param("sound", "UI_BUTTON_CLICK").toUpperCase(Locale.ROOT));
                    player.playSound(player.getLocation(), sound, 1.0f, 1.0f);
                } catch (IllegalArgumentException ignored) {}
            }
            case SELECT_LANGUAGE -> {
                String lang = action.param("language", "vi_VN");
                if (messages.setLanguage(player, lang)) {
                    messages.send(player, "language.changed", Map.of("language", lang));
                    renderIntoSession(player, session);
                }
            }
            case SELECT_LAND_TYPE -> { session.typeFilter = action.param("land_type", "ALL"); session.page = 1; renderIntoSession(player, session); }
            case CYCLE_FILTER -> {
                session.statusFilter = switch (session.statusFilter) {
                    case "ALL" -> "AVAILABLE";
                    case "AVAILABLE" -> "RENTED";
                    case "RENTED" -> "OWNED";
                    case "OWNED" -> "EXPIRED_LOCKED";
                    default -> "ALL";
                };
                session.page = 1;
                renderIntoSession(player, session);
            }
            case SET_SORT -> { session.sortMode = action.param("sort", "NAME_ASC"); session.page = 1; renderIntoSession(player, session); }
            case SET_VARIABLE -> session.variables.put(action.param("key", "k"), action.param("value", ""));
            case RENT_LAND -> {
                if (!player.hasPermission("valorialand.rent")) { messages.send(player, "general.no_permission"); return; }
                api.rent(player.getUniqueId(), targetLandId).whenComplete((res, err) -> Sync.main(plugin, () -> {
                    messages.send(player, res != null ? res.messageKey() : "general.error", Map.of("land_id", targetLandId));
                    if (res != null && res.success()) openMenu(player, "my-lands");
                }));
            }
            case RENEW_RENTAL -> {
                if (!player.hasPermission("valorialand.renew")) { messages.send(player, "general.no_permission"); return; }
                int days = action.paramInt("days", 30);
                api.renew(player.getUniqueId(), targetLandId, days).whenComplete((res, err) -> Sync.main(plugin, () ->
                        messages.send(player, res != null ? res.messageKey() : "general.error", Map.of("days", Integer.toString(days)))));
            }
            case PURCHASE_LAND -> {
                if (!player.hasPermission("valorialand.buy")) { messages.send(player, "general.no_permission"); return; }
                api.purchase(player.getUniqueId(), targetLandId).whenComplete((res, err) -> Sync.main(plugin, () -> {
                    messages.send(player, res != null ? res.messageKey() : "general.error", Map.of("land_id", targetLandId));
                    if (res != null && res.success()) openMenu(player, "my-lands");
                }));
            }
            case SELL_LAND -> {
                if (!player.hasPermission("valorialand.use")) return;
                api.sellToSystem(player.getUniqueId(), targetLandId).whenComplete((res, err) -> Sync.main(plugin, () ->
                        messages.send(player, res != null ? res.messageKey() : "general.error", Map.of("land_id", targetLandId, "amount", ""))));
            }
            case ABANDON_LAND -> api.abandon(player.getUniqueId(), targetLandId).whenComplete((res, err) -> Sync.main(plugin, () -> {
                messages.send(player, res != null ? res.messageKey() : "general.error", Map.of("land_id", targetLandId, "amount", ""));
                if (res != null && res.success()) openMenu(player, "my-lands");
            }));
            case ACCEPT_TRANSFER -> {
                String tid = session.variables.get("transfer_id");
                if (tid != null) {
                    api.acceptTransfer(player.getUniqueId(), UUID.fromString(tid)).whenComplete((res, err) -> Sync.main(plugin, () -> {
                        messages.send(player, res != null ? res.messageKey() : "general.error");
                        renderIntoSession(player, session);
                    }));
                }
            }
            case REJECT_TRANSFER -> {
                String tid = session.variables.get("transfer_id");
                if (tid != null) {
                    api.rejectTransfer(player.getUniqueId(), UUID.fromString(tid)).whenComplete((res, err) -> Sync.main(plugin, () -> {
                        messages.send(player, res != null ? res.messageKey() : "general.error");
                        renderIntoSession(player, session);
                    }));
                }
            }
            case ENABLE_LAND -> {
                if (!player.hasPermission("valorialand.admin")) { messages.send(player, "general.no_permission"); return; }
                adminService.setEnabled(targetLandId, true).whenComplete((r, e) -> Sync.main(plugin, () -> {
                    api.refreshLandCache(targetLandId);
                    messages.send(player, r != null ? r.messageKey() : "general.error", Map.of("id", targetLandId));
                    renderIntoSession(player, session);
                }));
            }
            case DISABLE_LAND -> {
                if (!player.hasPermission("valorialand.admin")) { messages.send(player, "general.no_permission"); return; }
                adminService.setEnabled(targetLandId, false).whenComplete((r, e) -> Sync.main(plugin, () -> {
                    api.refreshLandCache(targetLandId);
                    messages.send(player, r != null ? r.messageKey() : "general.error", Map.of("id", targetLandId));
                    renderIntoSession(player, session);
                }));
            }
            case UNLOCK_LAND -> {
                if (!player.hasPermission("valorialand.admin")) { messages.send(player, "general.no_permission"); return; }
                adminService.unlock(targetLandId).whenComplete((r, e) -> Sync.main(plugin, () -> {
                    api.refreshLandCache(targetLandId);
                    messages.send(player, r != null ? r.messageKey() : "general.error", Map.of("id", targetLandId));
                    renderIntoSession(player, session);
                }));
            }
            case DELETE_LAND -> {
                if (!player.hasPermission("valorialand.admin")) { messages.send(player, "general.no_permission"); return; }
                adminService.delete(targetLandId).whenComplete((r, e) -> Sync.main(plugin, () -> {
                    api.refreshLandCache(targetLandId);
                    messages.send(player, r != null ? r.messageKey() : "general.error", Map.of("id", targetLandId));
                    openMenu(player, "admin-dashboard");
                }));
            }
            case CREATE_LAND -> {
                String id = action.param("id", session.variables.getOrDefault("new_land_id", ""));
                if (id.isBlank()) {
                    messages.send(player, "admin.invalid_id");
                    return;
                }
                BiConsumer<Player, String> handler = createLandHandler;
                if (handler == null) {
                    messages.send(player, "gui.error.unavailable");
                    return;
                }
                handler.accept(player, id);
            }
            case EDIT_LAND -> {
                if (targetLandId.isBlank()) {
                    messages.send(player, "general.unknown_land");
                    return;
                }
                String property = action.param("property", "");
                String value = action.param("value", "");
                adminService.editForAdmin(player, targetLandId, property, value).whenComplete((result, error) ->
                        Sync.main(plugin, () -> {
                            if (error != null || result == null) {
                                plugin.getLogger().log(Level.WARNING, "GUI edit land failed for " + targetLandId, error);
                                messages.send(player, "general.error");
                                return;
                            }
                            messages.send(player, result.messageKey(), Map.of("id", targetLandId));
                            if (result.success()) api.refreshLandCache(targetLandId);
                            renderIntoSession(player, session);
                        }));
            }
            case TELEPORT_TO_LAND, TELEPORT_PREVIEW -> {
                if (teleportHandler != null && !targetLandId.isEmpty()) teleportHandler.accept(player, targetLandId);
            }
            case SHOW_BORDER -> {
                if (borderPreviewHandler != null && !targetLandId.isEmpty()) borderPreviewHandler.accept(player, targetLandId);
            }
            case BLOCKRULE_ADD -> {
                if (!player.hasPermission("valorialand.admin.blockrules")) { messages.send(player, "general.no_permission"); return; }
                if (chatPatternCaptureHandler != null) {
                    player.closeInventory();
                    chatPatternCaptureHandler.accept(player, targetLandId);
                } else {
                    messages.send(player, "general.error");
                }
            }
            case BLOCKRULE_SET_MODE -> {
                if (!player.hasPermission("valorialand.admin.blockrules")) { messages.send(player, "general.no_permission"); return; }
                boolean nextAudit = api.blockRulesService().toggleAuditMode();
                messages.send(player, "blocks.audit_toggled", Map.of("state", Boolean.toString(nextAudit)));
                renderIntoSession(player, session);
            }
            case BLOCKRULE_APPLY_PRESET -> {
                if (!player.hasPermission("valorialand.admin.blockrules")) { messages.send(player, "general.no_permission"); return; }
                String preset = action.param("preset", "builder");
                api.applyLandBlockRulePreset(targetLandId, preset).whenComplete((saved, error) ->
                        Sync.main(plugin, () -> {
                            if (error != null) {
                                plugin.getLogger().log(Level.WARNING,
                                        "Could not apply block-rule preset for land " + targetLandId, error);
                                messages.send(player, "general.error");
                            } else if (Boolean.TRUE.equals(saved)) {
                                messages.send(player, "blocks.rule_saved", Map.of("land_id", targetLandId));
                            } else {
                                messages.send(player, "general.error");
                            }
                        }));
            }
            case BLOCKRULE_REMOVE -> {
                String pattern = action.param("pattern", session.variables.getOrDefault("block_rule_pattern", ""));
                if (targetLandId.isBlank() || pattern.isBlank()) {
                    messages.send(player, "general.error");
                    return;
                }
                api.removeLandBlockRulePatternForAdmin(player, targetLandId, pattern).whenComplete((saved, error) ->
                        Sync.main(plugin, () -> {
                            if (error != null) {
                                plugin.getLogger().log(Level.WARNING,
                                        "Could not remove block-rule pattern from land " + targetLandId, error);
                                messages.send(player, "general.error");
                            } else if (Boolean.TRUE.equals(saved)) {
                                messages.send(player, "blocks.rule_saved", Map.of("land_id", targetLandId));
                                loadBlockRulePatterns(player, session);
                            } else {
                                messages.send(player, "general.error");
                            }
                        }));
            }
            case RUN_PLAYER_COMMAND -> {
                if (!snapshot.global().allowCommandActions()) return;
                String cmd = action.param("command", "");
                if (GuiAction.isSafeCommand(cmd, snapshot.global().allowedCommands())) {
                    player.performCommand(cmd);
                }
            }
            case RUN_CONSOLE_COMMAND -> {
                if (!snapshot.global().allowCommandActions()) return;
                String cmd = action.param("command", "");
                if (GuiAction.isSafeCommand(cmd, snapshot.global().allowedCommands())) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                }
            }
            default -> {}
        }
    }

    private ExpressionEngine.EvalContext buildContext(Player player, SessionHolder session, Land land) {
        UUID playerId = player.getUniqueId();
        int rentedCount = 0;
        int ownedCount = 0;
        for (Land cachedLand : api.cachedLands()) {
            if (!api.getCachedHolder(cachedLand.id()).filter(playerId::equals).isPresent()) continue;
            if (api.getCachedRentalExpiry(cachedLand.id()).isPresent()) rentedCount++;
            else if (cachedLand.status() == LandStatus.OWNED || cachedLand.status() == LandStatus.MAINTENANCE) {
                ownedCount++;
            }
        }
        final int resolvedRentedCount = rentedCount;
        final int resolvedOwnedCount = ownedCount;
        Set<String> limitGroups = new HashSet<>();
        for (var permission : player.getEffectivePermissions()) {
            String node = permission.getPermission();
            if (permission.getValue() && node.startsWith("valorialand.limit.")) {
                limitGroups.add(node.substring("valorialand.limit.".length()));
            }
        }
        var playerLimits = api.limitService().resolveGroupLimit(limitGroups);
        return new ExpressionEngine.EvalContext() {
            @Override
            public Object variable(String name) {
                return switch (name) {
                    case "status" -> land == null ? "" : land.status().name();
                    case "land_type" -> land == null ? session.typeFilter : land.type();
                    case "rent_price" -> land == null ? 0.0 : land.rentalPrice();
                    case "sale_price" -> land == null ? 0.0 : land.salePrice();
                    case "rent_enabled" -> true;
                    case "sale_enabled" -> true;
                    case "balance" -> api.economyService().getCachedBalance(playerId);
                    case "player.lands_rented" -> resolvedRentedCount;
                    case "player.lands_owned" -> resolvedOwnedCount;
                    case "limit.rent" -> playerLimits.maxRented();
                    case "limit.own" -> playerLimits.maxOwned();
                    case "page" -> session.page;
                    case "max_page" -> session.maxPage;
                    case "y" -> player.getLocation().getBlockY();
                    case "world" -> player.getWorld().getName();
                    case "role" -> land == null ? LandRole.VISITOR.name()
                            : api.resolveRole(player.getUniqueId(), land.id()).name();
                    case "filter.status" -> session.statusFilter;
                    case "filter.type" -> session.typeFilter;
                    default -> session.variables.getOrDefault(name, "");
                };
            }

            @Override
            public boolean hasPermission(String node) { return player.hasPermission(node); }
            @Override
            public boolean hasItem(String name) {
                Material material = Material.matchMaterial(name);
                return material != null && player.getInventory().contains(material);
            }
            @Override
            public boolean isMine() {
                if (land == null) return false;
                return api.getCachedHolder(land.id()).map(u -> u.equals(player.getUniqueId())).orElse(false);
            }
            @Override
            public boolean isAdmin() { return player.hasPermission("valorialand.admin"); }
        };
    }

    private Map<String, String> landPlaceholders(Land land, SessionHolder session) {
        Map<String, String> ph = new HashMap<>();
        ph.put("page", Integer.toString(session.page));
        ph.put("max_page", Integer.toString(session.maxPage));
        ph.put("filter_status", session.statusFilter);
        ph.put("filter_type", session.typeFilter);
        ph.put("sort", session.sortMode);
        if (land != null) {
            ph.put("id", land.id());
            ph.put("land_id", land.id());
            ph.put("name", land.name());
            ph.put("type", land.type());
            ph.put("status", land.status().name());
            ph.put("world", String.valueOf(land.worldName()));
            ph.put("area", Long.toString(land.area()));
            ph.put("rental_price", api.formatAmount(land.rentalPrice()));
            ph.put("sale_price", api.formatAmount(land.salePrice()));
        } else {
            ph.put("id", session.selectedLandId == null ? "-" : session.selectedLandId);
            ph.put("land_id", session.selectedLandId == null ? "-" : session.selectedLandId);
            ph.put("name", "-");
            ph.put("status", "-");
        }
        return ph;
    }

    private Map<String, String> entryPlaceholders(CollectionEntry entry, SessionHolder session) {
        Map<String, String> ph = landPlaceholders(entry.land(), session);
        if (entry.transfer() != null) {
            ph.put("transfer_id", entry.transfer().id().toString());
            ph.put("land_id", entry.transfer().landId());
        }
        if (entry.transaction() != null) {
            ph.put("tx_id", entry.transaction().id().toString());
            ph.put("tx_type", entry.transaction().type());
            ph.put("tx_status", entry.transaction().status().name());
            ph.put("tx_amount", api.formatAmount(entry.transaction().amount()));
        }
        if (entry.landType() != null) {
            ph.put("land_type", entry.landType());
        }
        if (entry.memberUuid() != null) ph.put("player_uuid", entry.memberUuid());
        if (entry.blockRulePattern() != null) ph.put("pattern", entry.blockRulePattern());
        if (entry.label() != null) {
            ph.put("name", entry.label());
            ph.put("label", entry.label());
        }
        return ph;
    }

    private String resolveMessageKey(Player player, String value) {
        if (value == null) return "";
        if (value.startsWith("@")) {
            return messages.get(player, value.substring(1));
        }
        return value;
    }

    private boolean isBedrockMode(Player player) {
        String mode = snapshot == null ? "auto" : snapshot.global().bedrockMode();
        if ("on".equalsIgnoreCase(mode)) return true;
        if ("off".equalsIgnoreCase(mode)) return false;
        return player.getName().startsWith(".");
    }

    private static String mapClickType(ClickType type) {
        return switch (type) {
            case RIGHT -> "right";
            case SHIFT_LEFT -> "shift-left";
            case SHIFT_RIGHT -> "shift-right";
            case MIDDLE -> "middle";
            case DROP, CONTROL_DROP -> "drop";
            default -> "left";
        };
    }
}
