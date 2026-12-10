package vn.valoria.land.listener;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockPosition;
import vn.valoria.land.api.model.BlockRuleAction;
import vn.valoria.land.api.model.BlockRuleDecision;
import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.LandPermission;
import vn.valoria.land.api.model.LandRole;
import vn.valoria.land.localization.MessageService;
import vn.valoria.land.permission.PermissionNodes;
import vn.valoria.land.rules.BlockRulesService;
import vn.valoria.land.service.ValoriaLandApiImpl;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Enforces Role Permissions + Compiled Block Rules + Quotas with O(1) SpatialIndex lookup (zero DB queries).
 */
public final class ProtectionListener implements Listener {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final JavaPlugin plugin;
    private final ValoriaLandApiImpl api;
    private final MessageService messages;
    private final Map<UUID, Long> feedbackCooldowns = new ConcurrentHashMap<>();
    private final Map<String, Boolean> tickDedupe = new ConcurrentHashMap<>();
    private volatile long lastDedupeTick = -1L;

    public ProtectionListener(JavaPlugin plugin, ValoriaLandApiImpl api, MessageService messages) {
        this.plugin = plugin;
        this.api = api;
        this.messages = messages;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        Block block = event.getBlock();
        Location loc = block.getLocation();
        Optional<String> landOpt = findLand(loc);
        if (landOpt.isEmpty()) return;
        String landId = landOpt.get();

        if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, LandPermission.PLACE)) {
            event.setCancelled(true);
            sendFeedback(player, landId, BlockRuleAction.PLACE, block.getType().name(), "role permission");
            return;
        }
        if (player.hasPermission(PermissionNodes.BYPASS_BLOCKRULES)) return;

        BlockKey key = resolveBlockKey(block);
        LandRole role = api.resolveRole(player.getUniqueId(), landId);
        BlockRuleDecision decision = evaluateDeduped(player.getUniqueId(), loc, BlockRuleAction.PLACE,
                () -> api.blockRulesService().evaluate(player.getUniqueId(), landId, role, BlockRuleAction.PLACE, key));
        if (!decision.allowed()) {
            event.setCancelled(true);
            sendFeedback(player, landId, BlockRuleAction.PLACE, key.toString(), decision.reason());
            return;
        }
        if (!player.hasPermission(PermissionNodes.BYPASS_BLOCKLIMIT)) {
            BlockRuleDecision quota = api.blockRulesService().checkQuotaOnPlace(landId, key);
            if (!quota.allowed()) {
                event.setCancelled(true);
                messages.send(player, "blocks.quota_reached", Map.of(
                        "block", key.toString(), "limit", quota.reason(), "land_name", landName(landId)));
                return;
            }
        }
        api.blockRulesService().incrementCounter(landId, key, 1);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        Block block = event.getBlock();
        Location loc = block.getLocation();
        Optional<String> landOpt = findLand(loc);
        if (landOpt.isEmpty()) return;
        String landId = landOpt.get();

        if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, LandPermission.BREAK)) {
            event.setCancelled(true);
            sendFeedback(player, landId, BlockRuleAction.BREAK, block.getType().name(), "role permission");
            return;
        }
        BlockKey key = resolveBlockKey(block);
        if (!player.hasPermission(PermissionNodes.BYPASS_BLOCKRULES)) {
            LandRole role = api.resolveRole(player.getUniqueId(), landId);
            BlockRuleDecision decision = evaluateDeduped(player.getUniqueId(), loc, BlockRuleAction.BREAK,
                    () -> api.blockRulesService().evaluate(player.getUniqueId(), landId, role, BlockRuleAction.BREAK, key));
            if (!decision.allowed()) {
                event.setCancelled(true);
                sendFeedback(player, landId, BlockRuleAction.BREAK, key.toString(), decision.reason());
                return;
            }
        }
        api.blockRulesService().incrementCounter(landId, key, -1);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null) return;
        Player player = event.getPlayer();
        Location loc = block.getLocation();
        Optional<String> landOpt = findLand(loc);
        if (landOpt.isEmpty()) return;
        String landId = landOpt.get();

        if (event.getAction() == Action.PHYSICAL) {
            if (block.getType() == Material.FARMLAND) {
                if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, LandPermission.TRAMPLE)) {
                    event.setCancelled(true);
                    return;
                }
                if (!player.hasPermission(PermissionNodes.BYPASS_BLOCKRULES)) {
                    BlockKey key = resolveBlockKey(block);
                    LandRole role = api.resolveRole(player.getUniqueId(), landId);
                    BlockRuleDecision dec = api.blockRulesService().evaluate(
                            player.getUniqueId(), landId, role, BlockRuleAction.TRAMPLE, key);
                    if (!dec.allowed()) event.setCancelled(true);
                }
            }
            return;
        }

        boolean isContainer = block.getState() instanceof InventoryHolder;
        LandPermission perm = isContainer ? LandPermission.CONTAINER : LandPermission.INTERACT;
        BlockRuleAction ruleAction = isContainer ? BlockRuleAction.CONTAINER : BlockRuleAction.INTERACT;

        if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, perm)) {
            event.setCancelled(true);
            sendFeedback(player, landId, ruleAction, block.getType().name(), "role permission");
            return;
        }
        if (!player.hasPermission(PermissionNodes.BYPASS_BLOCKRULES)) {
            BlockKey key = resolveBlockKey(block);
            LandRole role = api.resolveRole(player.getUniqueId(), landId);
            BlockRuleDecision dec = evaluateDeduped(player.getUniqueId(), loc, ruleAction,
                    () -> api.blockRulesService().evaluate(player.getUniqueId(), landId, role, ruleAction, key));
            if (!dec.allowed()) {
                event.setCancelled(true);
                sendFeedback(player, landId, ruleAction, key.toString(), dec.reason());
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        handleBucket(event.getPlayer(), event.getBlock().getLocation(), event.getBucket().name(), event);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        handleBucket(event.getPlayer(), event.getBlock().getLocation(), event.getBlock().getType().name(), event);
    }

    private void handleBucket(Player player, Location loc, String blockName, org.bukkit.event.Cancellable event) {
        Optional<String> landOpt = findLand(loc);
        if (landOpt.isEmpty()) return;
        String landId = landOpt.get();
        if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, LandPermission.BUCKET)) {
            event.setCancelled(true);
            sendFeedback(player, landId, BlockRuleAction.BUCKET, blockName, "role permission");
            return;
        }
        if (!player.hasPermission(PermissionNodes.BYPASS_BLOCKRULES)) {
            LandRole role = api.resolveRole(player.getUniqueId(), landId);
            BlockRuleDecision dec = api.blockRulesService().evaluate(
                    player.getUniqueId(), landId, role, BlockRuleAction.BUCKET, BlockKey.vanilla(blockName));
            if (!dec.allowed()) {
                event.setCancelled(true);
                sendFeedback(player, landId, BlockRuleAction.BUCKET, blockName, dec.reason());
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        filterExplosion(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        filterExplosion(event.blockList());
    }

    private void filterExplosion(java.util.List<Block> blocks) {
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            Block b = it.next();
            Optional<String> landOpt = findLand(b.getLocation());
            if (landOpt.isEmpty()) continue;
            BlockKey key = resolveBlockKey(b);
            BlockRuleDecision dec = api.blockRulesService().evaluate(
                    null, landOpt.get(), LandRole.VISITOR, BlockRuleAction.EXPLODE, key);
            if (!dec.allowed()) it.remove();
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFireBurn(BlockBurnEvent event) {
        Optional<String> landOpt = findLand(event.getBlock().getLocation());
        if (landOpt.isEmpty()) return;
        BlockKey key = resolveBlockKey(event.getBlock());
        if (!api.blockRulesService().evaluate(null, landOpt.get(), LandRole.VISITOR, BlockRuleAction.FIRE, key).allowed()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFireIgnite(BlockIgniteEvent event) {
        Optional<String> landOpt = findLand(event.getBlock().getLocation());
        if (landOpt.isEmpty()) return;
        BlockKey key = resolveBlockKey(event.getBlock());
        LandRole role = event.getPlayer() == null ? LandRole.VISITOR
                : api.resolveRole(event.getPlayer().getUniqueId(), landOpt.get());
        UUID pid = event.getPlayer() == null ? null : event.getPlayer().getUniqueId();
        if (!api.blockRulesService().evaluate(pid, landOpt.get(), role, BlockRuleAction.FIRE, key).allowed()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block b : event.getBlocks()) {
            Optional<String> landOpt = findLand(b.getLocation());
            if (landOpt.isPresent() && !api.blockRulesService().evaluate(
                    null, landOpt.get(), LandRole.VISITOR, BlockRuleAction.PISTON, resolveBlockKey(b)).allowed()) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block b : event.getBlocks()) {
            Optional<String> landOpt = findLand(b.getLocation());
            if (landOpt.isPresent() && !api.blockRulesService().evaluate(
                    null, landOpt.get(), LandRole.VISITOR, BlockRuleAction.PISTON, resolveBlockKey(b)).allowed()) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFluidFlow(BlockFromToEvent event) {
        Optional<String> landOpt = findLand(event.getToBlock().getLocation());
        if (landOpt.isEmpty()) return;
        BlockKey key = resolveBlockKey(event.getBlock());
        if (!api.blockRulesService().evaluate(null, landOpt.get(), LandRole.VISITOR, BlockRuleAction.FLUID_FLOW, key).allowed()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        Optional<String> landOpt = findLand(event.getBlock().getLocation());
        if (landOpt.isEmpty()) return;
        BlockKey key = resolveBlockKey(event.getBlock());
        if (!api.blockRulesService().evaluate(null, landOpt.get(), LandRole.VISITOR, BlockRuleAction.GROW, key).allowed()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Location loc = event.getRightClicked().getLocation();
        Optional<String> landOpt = findLand(loc);
        if (landOpt.isEmpty()) return;
        Player player = event.getPlayer();
        if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, LandPermission.ENTITY)) {
            event.setCancelled(true);
            return;
        }
        Optional<BlockKey> customEntity = api.providerRegistry().resolveEntity(event.getRightClicked().getUniqueId());
        if (customEntity.isPresent() && !player.hasPermission(PermissionNodes.BYPASS_BLOCKRULES)) {
            LandRole role = api.resolveRole(player.getUniqueId(), landOpt.get());
            BlockRuleDecision dec = api.blockRulesService().evaluate(
                    player.getUniqueId(), landOpt.get(), role, BlockRuleAction.INTERACT, customEntity.get());
            if (!dec.allowed()) {
                event.setCancelled(true);
                sendFeedback(player, landOpt.get(), BlockRuleAction.INTERACT, customEntity.get().toString(), dec.reason());
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        if (!(event.getRemover() instanceof Player player)) return;
        Location loc = event.getEntity().getLocation();
        if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, LandPermission.ENTITY)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player)) return;
        Location loc = event.getEntity().getLocation();
        LandPermission perm = event.getEntity() instanceof Player ? LandPermission.PVP : LandPermission.ENTITY;
        if (!api.getPermissionAPI().hasPermission(player.getUniqueId(), loc, perm)) {
            event.setCancelled(true);
        }
    }

    private Optional<String> findLand(Location loc) {
        if (loc == null || loc.getWorld() == null) return Optional.empty();
        return api.spatialIndex().findAt(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
    }

    private BlockKey resolveBlockKey(Block block) {
        Material type = block.getType();
        if (isPotentialCustomMaterial(type) && !api.providerRegistry().getProviders().isEmpty()) {
            BlockPosition pos = new BlockPosition(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
            Optional<BlockKey> custom = api.providerRegistry().resolveBlock(pos);
            if (custom.isPresent()) return custom.get();
        }
        return BlockKey.vanilla(type.name());
    }

    private static boolean isPotentialCustomMaterial(Material material) {
        return material == Material.NOTE_BLOCK || material == Material.TRIPWIRE
                || material == Material.BROWN_MUSHROOM_BLOCK || material == Material.RED_MUSHROOM_BLOCK
                || material == Material.MUSHROOM_STEM || material == Material.BARRIER;
    }

    private BlockRuleDecision evaluateDeduped(UUID player, Location loc, BlockRuleAction action,
                                              java.util.function.Supplier<BlockRuleDecision> supplier) {
        long tick = Bukkit.getCurrentTick();
        if (tick != lastDedupeTick) {
            tickDedupe.clear();
            lastDedupeTick = tick;
        }
        String token = player + "|" + loc.getBlockX() + "," + loc.getBlockY() + "," + loc.getBlockZ() + "|" + action.name() + "|" + tick;
        Boolean prev = tickDedupe.get(token);
        if (prev != null) {
            return prev ? BlockRuleDecision.allow("dedupe", "cached-tick")
                    : BlockRuleDecision.deny("dedupe", "cached-tick", false);
        }
        BlockRuleDecision decision = supplier.get();
        tickDedupe.put(token, decision.allowed());
        return decision;
    }

    private void sendFeedback(Player player, String landId, BlockRuleAction action, String blockName, String reason) {
        BlockRulesService.Snapshot snap = api.blockRulesService().currentSnapshot();
        long now = System.currentTimeMillis();
        long cooldownMs = Math.max(0, api.blockRulesService().currentSnapshot() != null ? 1000L : 1000L);
        Long last = feedbackCooldowns.get(player.getUniqueId());
        if (last != null && (now - last) < cooldownMs) return;
        feedbackCooldowns.put(player.getUniqueId(), now);

        String template = messages.get(player, "blocks.denied");
        String rendered = template
                .replace("{action}", action.configKey())
                .replace("{block}", MessageService.escapeUserInput(blockName))
                .replace("{land_name}", MessageService.escapeUserInput(landName(landId)))
                .replace("{reason}", MessageService.escapeUserInput(reason == null ? "" : reason));
        player.sendActionBar(MM.deserialize(rendered));
        try {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.7f, 1.0f);
        } catch (Throwable ignored) {}
    }

    private String landName(String landId) {
        return api.getCachedLand(landId).map(Land::name).orElse(landId);
    }
}
