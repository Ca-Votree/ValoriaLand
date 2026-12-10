package vn.valoria.land.rules;

import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockKeyKind;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Dense-ID registry for vanilla and custom BlockKeys, tags, aliases, and built-in semantic groups.
 */
public final class BlockKeyRegistry {
    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final List<BlockKey> byId = new ArrayList<>();
    private final Map<String, Integer> idByKey = new HashMap<>();
    private final Map<String, Set<Integer>> tags = new ConcurrentHashMap<>();
    private final Map<String, String> aliases = new ConcurrentHashMap<>();

    public BlockKeyRegistry() {
        registerDefaultMinecraftTags();
    }

    public int register(BlockKey key) {
        String canonical = key.toString();
        lock.writeLock().lock();
        try {
            Integer existing = idByKey.get(canonical);
            if (existing != null) return existing;
            int id = byId.size();
            byId.add(key);
            idByKey.put(canonical, id);
            return id;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void registerVanillaMaterials(Iterable<String> materialNames) {
        for (String name : materialNames) {
            if (name != null && !name.isBlank()) {
                register(BlockKey.vanilla(name));
            }
        }
    }

    public void registerTag(String tagName, Iterable<BlockKey> keys) {
        String normalized = normalizeTagName(tagName);
        Set<Integer> ids = tags.computeIfAbsent(normalized, ignored -> ConcurrentHashMap.newKeySet());
        for (BlockKey key : keys) {
            ids.add(register(key));
        }
    }

    public void setAliases(Map<String, String> aliasMap) {
        aliases.clear();
        if (aliasMap != null) {
            aliasMap.forEach((k, v) -> aliases.put(k.toLowerCase(Locale.ROOT), v.toLowerCase(Locale.ROOT)));
        }
    }

    public String resolveAlias(String rawName) {
        String lower = rawName.toLowerCase(Locale.ROOT);
        return aliases.getOrDefault(lower, lower);
    }

    public int idOf(BlockKey key) {
        String canonical = key.toString();
        lock.readLock().lock();
        try {
            Integer existing = idByKey.get(canonical);
            if (existing != null) return existing;
        } finally {
            lock.readLock().unlock();
        }
        return register(key);
    }

    public Optional<Integer> findId(BlockKey key) {
        lock.readLock().lock();
        try {
            return Optional.ofNullable(idByKey.get(key.toString()));
        } finally {
            lock.readLock().unlock();
        }
    }

    public Optional<BlockKey> getById(int id) {
        lock.readLock().lock();
        try {
            if (id < 0 || id >= byId.size()) return Optional.empty();
            return Optional.of(byId.get(id));
        } finally {
            lock.readLock().unlock();
        }
    }

    public int size() {
        lock.readLock().lock();
        try {
            return byId.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public List<BlockKey> allKeys() {
        lock.readLock().lock();
        try {
            return List.copyOf(byId);
        } finally {
            lock.readLock().unlock();
        }
    }

    public BitSet tagBitSet(String tagName) {
        String normalized = normalizeTagName(tagName);
        Set<Integer> ids = tags.get(normalized);
        if (ids == null && !normalized.contains(":")) {
            ids = tags.get("minecraft:" + normalized);
        }
        BitSet bitSet = new BitSet();
        if (ids != null) {
            ids.forEach(bitSet::set);
        }
        return bitSet;
    }

    public Collection<String> knownGroupNames() {
        return List.of("container", "door", "redstone", "ore", "crop", "dangerous",
                "admin-only", "natural", "liquid", "falling", "custom", "furniture", "vanilla");
    }

    public BitSet builtinGroupBitSet(String groupName) {
        String g = groupName.toLowerCase(Locale.ROOT);
        BitSet bits = new BitSet();
        lock.readLock().lock();
        try {
            for (int i = 0; i < byId.size(); i++) {
                BlockKey key = byId.get(i);
                if (matchesBuiltinGroup(g, key)) {
                    bits.set(i);
                }
            }
        } finally {
            lock.readLock().unlock();
        }
        return bits;
    }

    public Optional<String> suggestClosestKey(String input) {
        String target = input.toLowerCase(Locale.ROOT);
        lock.readLock().lock();
        try {
            String best = null;
            int bestDist = Integer.MAX_VALUE;
            for (BlockKey key : byId) {
                String candidate = key.id();
                int dist = levenshtein(target, candidate);
                if (dist < bestDist && dist <= 3) {
                    bestDist = dist;
                    best = key.canonicalName();
                }
            }
            return Optional.ofNullable(best);
        } finally {
            lock.readLock().unlock();
        }
    }

    private boolean matchesBuiltinGroup(String group, BlockKey key) {
        String id = key.id();
        return switch (group) {
            case "vanilla" -> key.kind() == BlockKeyKind.VANILLA;
            case "custom" -> key.kind() == BlockKeyKind.CUSTOM_BLOCK || key.kind() == BlockKeyKind.FURNITURE;
            case "furniture" -> key.kind() == BlockKeyKind.FURNITURE;
            case "itemsadder" -> "itemsadder".equals(key.namespace());
            case "oraxen" -> "oraxen".equals(key.namespace());
            case "container" -> id.contains("chest") || id.contains("barrel") || id.contains("shulker_box")
                    || id.equals("hopper") || id.equals("furnace") || id.equals("blast_furnace")
                    || id.equals("smoker") || id.equals("dispenser") || id.equals("dropper")
                    || id.equals("brewing_stand");
            case "door" -> id.endsWith("_door") || id.endsWith("_trapdoor") || id.endsWith("_fence_gate");
            case "redstone" -> id.contains("redstone") || id.equals("repeater") || id.equals("comparator")
                    || id.equals("observer") || id.contains("piston") || id.equals("hopper")
                    || id.equals("lever") || id.endsWith("_button") || id.endsWith("_pressure_plate")
                    || id.equals("daylight_detector") || id.equals("target") || id.equals("tripwire_hook");
            case "ore" -> id.endsWith("_ore") || id.equals("ancient_debris");
            case "crop" -> id.equals("wheat") || id.equals("carrots") || id.equals("potatoes")
                    || id.equals("beetroots") || id.equals("nether_wart") || id.equals("cocoa")
                    || id.equals("sweet_berry_bush") || id.equals("melon_stem") || id.equals("pumpkin_stem")
                    || id.equals("sugar_cane") || id.equals("bamboo");
            case "dangerous" -> id.equals("tnt") || id.equals("lava") || id.equals("fire")
                    || id.equals("soul_fire") || id.equals("respawn_anchor") || id.equals("end_crystal");
            case "admin-only" -> id.equals("bedrock") || id.equals("barrier") || id.endsWith("_command_block")
                    || id.equals("structure_block") || id.equals("jigsaw") || id.equals("light")
                    || id.equals("spawner");
            case "natural" -> id.equals("dirt") || id.equals("grass_block") || id.equals("short_grass")
                    || id.equals("tall_grass") || id.equals("stone") || id.equals("cobblestone")
                    || id.equals("sand") || id.equals("gravel") || id.endsWith("_log") || id.endsWith("_leaves");
            case "liquid" -> id.equals("water") || id.equals("lava");
            case "falling" -> id.equals("sand") || id.equals("red_sand") || id.equals("gravel")
                    || id.equals("anvil") || id.equals("chipped_anvil") || id.equals("damaged_anvil")
                    || id.endsWith("_concrete_powder");
            default -> false;
        };
    }

    private void registerDefaultMinecraftTags() {
        registerTag("minecraft:crops", List.of(
                BlockKey.vanilla("wheat"), BlockKey.vanilla("carrots"), BlockKey.vanilla("potatoes"),
                BlockKey.vanilla("beetroots"), BlockKey.vanilla("nether_wart"), BlockKey.vanilla("melon_stem"),
                BlockKey.vanilla("pumpkin_stem")));
        registerTag("minecraft:logs", List.of(
                BlockKey.vanilla("oak_log"), BlockKey.vanilla("spruce_log"), BlockKey.vanilla("birch_log"),
                BlockKey.vanilla("jungle_log"), BlockKey.vanilla("acacia_log"), BlockKey.vanilla("dark_oak_log"),
                BlockKey.vanilla("mangrove_log"), BlockKey.vanilla("cherry_log"), BlockKey.vanilla("crimson_stem"),
                BlockKey.vanilla("warped_stem")));
    }

    private static String normalizeTagName(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("#")) s = s.substring(1);
        return s.contains(":") ? s : "minecraft:" + s;
    }

    private static int levenshtein(String a, String b) {
        int[] dp = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) dp[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int prev = dp[0];
            dp[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int temp = dp[j];
                dp[j] = a.charAt(i - 1) == b.charAt(j - 1)
                        ? prev
                        : 1 + Math.min(prev, Math.min(dp[j], dp[j - 1]));
                prev = temp;
            }
        }
        return dp[b.length()];
    }
}
