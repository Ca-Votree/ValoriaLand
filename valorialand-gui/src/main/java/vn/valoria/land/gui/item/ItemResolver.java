package vn.valoria.land.gui.item;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.SkullMeta;
import vn.valoria.land.gui.expr.ExpressionEngine;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Resolves ItemDefinitions to Bukkit ItemStacks with provider fallback, warn-once logging, and base caching.
 */
public final class ItemResolver {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final Logger logger;
    private final Set<String> warnedOnce = ConcurrentHashMap.newKeySet();
    private final Cache<String, ItemStack> baseCache = Caffeine.newBuilder()
            .maximumSize(1000)
            .expireAfterWrite(Duration.ofMinutes(10))
            .build();
    private volatile Material globalFallback = Material.STONE;
    private volatile Function<String, Boolean> customItemAvailable = spec -> false;

    public ItemResolver(Logger logger) {
        this.logger = logger;
    }

    public void setGlobalFallback(Material material) {
        this.globalFallback = material == null ? Material.STONE : material;
    }

    public void setCustomItemAvailable(Function<String, Boolean> checker) {
        this.customItemAvailable = checker == null ? s -> false : checker;
    }

    public void invalidateCache() {
        baseCache.invalidateAll();
    }

    public ItemStack resolve(
            String diagPath,
            MenuItemDefinition def,
            MenuItemDefinition.StateVariant variant,
            Map<String, String> placeholders,
            ExpressionEngine.EvalContext exprContext,
            Function<String, String> textResolver,
            boolean bedrockTrim) {
        ItemStack base = resolveBase(diagPath, variant.itemSpec(), variant.fallbackMaterial(),
                variant.customModelData(), def.itemModel(), def.dyedColor(), def.unbreakable(),
                variant.glow(), variant.hideFlags(), def.amount());

        ItemMeta meta = base.getItemMeta();
        if (meta != null) {
            if (variant.name() != null && !variant.name().isEmpty()) {
                String rawName = applyPlaceholders(textResolver.apply(variant.name()), placeholders);
                meta.displayName(MM.deserialize(bedrockTrim ? trimForBedrock(rawName, 64) : rawName));
            }
            if (variant.lore() != null && !variant.lore().isEmpty()) {
                List<Component> lore = new ArrayList<>();
                for (MenuItemDefinition.LoreLine line : variant.lore()) {
                    if (line.showIf() != null && !line.showIf().evaluate(exprContext)) continue;
                    String rawLine = applyPlaceholders(textResolver.apply(line.text()), placeholders);
                    lore.add(MM.deserialize(bedrockTrim ? trimForBedrock(rawLine, 80) : rawLine));
                    if (bedrockTrim && lore.size() >= 8) break;
                }
                meta.lore(lore);
            }
            base.setItemMeta(meta);
        }
        return base;
    }

    private ItemStack resolveBase(
            String diagPath, String spec, String fallbackName,
            Integer customModelData, String itemModel, String dyedColor,
            boolean unbreakable, boolean glow, boolean hideFlags, int amount) {
        String cacheKey = spec + "|" + fallbackName + "|" + customModelData + "|"
                + itemModel + "|" + dyedColor + "|" + unbreakable + "|" + glow + "|" + hideFlags;
        ItemStack cached = baseCache.getIfPresent(cacheKey);
        if (cached != null) {
            ItemStack clone = cached.clone();
            clone.setAmount(amount);
            return clone;
        }

        Material material = resolveMaterial(diagPath, spec, fallbackName);
        ItemStack item = new ItemStack(material, amount);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            Integer cmd = customModelData != null ? customModelData : parseInlineCustomModelData(spec);
            if (cmd != null) {
                meta.setCustomModelData(cmd);
            }
            if (itemModel != null && !itemModel.isBlank()) {
                NamespacedKey key = NamespacedKey.fromString(itemModel);
                if (key != null) meta.setItemModel(key);
            }
            if (spec != null && spec.toLowerCase(Locale.ROOT).startsWith("head:") && meta instanceof SkullMeta skull) {
                String target = spec.substring("head:".length()).trim();
                if (!target.isEmpty() && target.length() <= 16) {
                    skull.setOwningPlayer(Bukkit.getOfflinePlayer(target));
                }
            }
            if (dyedColor != null && meta instanceof LeatherArmorMeta leather) {
                try {
                    String hex = dyedColor.startsWith("#") ? dyedColor.substring(1) : dyedColor;
                    leather.setColor(Color.fromRGB(Integer.parseInt(hex, 16)));
                } catch (NumberFormatException ignored) {}
            }
            if (unbreakable) meta.setUnbreakable(true);
            if (glow) {
                meta.addEnchant(Enchantment.UNBREAKING, 1, true);
                meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            }
            if (hideFlags) {
                meta.addItemFlags(ItemFlag.values());
            }
            item.setItemMeta(meta);
        }
        baseCache.put(cacheKey, item.clone());
        return item;
    }

    private Material resolveMaterial(String diagPath, String spec, String fallbackName) {
        if (spec != null && !spec.isBlank()) {
            String trimmed = spec.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.startsWith("head:")) {
                return Material.PLAYER_HEAD;
            }
            if (lower.startsWith("model:")) {
                String matPart = trimmed.substring("model:".length());
                int brace = matPart.indexOf('{');
                if (brace > 0) matPart = matPart.substring(0, brace);
                Material matched = Material.matchMaterial(matPart.trim());
                if (matched != null) return matched;
            }
            if (lower.startsWith("itemsadder:") || lower.startsWith("oraxen:")) {
                if (!Boolean.TRUE.equals(customItemAvailable.apply(trimmed))) {
                    warnOnce(diagPath, "provider for '" + trimmed + "' is unavailable, using fallback");
                }
                // Fallback to configured fallback material on Chest GUI when provider item isn't resolved
            } else {
                String matName = lower.startsWith("vanilla:") ? trimmed.substring("vanilla:".length()) : trimmed;
                Material matched = Material.matchMaterial(matName);
                if (matched != null) return matched;
                warnOnce(diagPath, "invalid material '" + trimmed + "', using fallback");
            }
        }
        if (fallbackName != null && !fallbackName.isBlank()) {
            Material fb = Material.matchMaterial(fallbackName.trim());
            if (fb != null) return fb;
            warnOnce(diagPath + ".fallback", "invalid fallback material '" + fallbackName + "'");
        }
        return globalFallback;
    }

    private Integer parseInlineCustomModelData(String spec) {
        if (spec == null) return null;
        int idx = spec.indexOf("custom_model_data:");
        if (idx < 0) return null;
        int start = idx + "custom_model_data:".length();
        int end = start;
        while (end < spec.length() && Character.isDigit(spec.charAt(end))) end++;
        if (end > start) {
            try { return Integer.parseInt(spec.substring(start, end)); } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private void warnOnce(String path, String message) {
        if (warnedOnce.add(path + ":" + message)) {
            logger.warning(path + ": " + message);
        }
    }

    private static String applyPlaceholders(String template, Map<String, String> placeholders) {
        if (template == null) return "";
        String out = template;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            out = out.replace("{" + entry.getKey() + "}", entry.getValue() == null ? "" : entry.getValue());
        }
        return out;
    }

    private static String trimForBedrock(String text, int maxLen) {
        if (text.length() <= maxLen) return text;
        return text.substring(0, maxLen - 3) + "...";
    }
}
