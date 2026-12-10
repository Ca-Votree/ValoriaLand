package vn.valoria.land.rules;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import vn.valoria.land.api.BlockRulesAPI;
import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockKeyKind;
import vn.valoria.land.api.model.BlockRuleAction;
import vn.valoria.land.api.model.BlockRuleDecision;
import vn.valoria.land.api.model.LandRole;

import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Compiled BitSet-backed Block Rules Engine with scope hierarchy, quota counters, and atomic reload.
 */
public final class BlockRulesService implements BlockRulesAPI {
    public record CacheMetrics(double hitRate, long hitCount, long requestCount) {}
    public enum Mode { WHITELIST, BLACKLIST, RESTRICT }
    public enum DefaultMode { INHERIT, ALLOW_ALL, DENY_ALL }
    public enum EvaluationMode { FIRST_MATCH, DENY_OVERRIDES }
    public enum CustomNotReadyPolicy { FAIL_CLOSED, FAIL_OPEN }

    public record CompiledRule(
            Mode mode,
            BitSet positiveMask,
            BitSet negativeMask,
            String source,
            List<PatternParser.ConditionalRule> conditionals
    ) {
        public boolean matches(int keyId) {
            return positiveMask.get(keyId) && !negativeMask.get(keyId);
        }
    }

    public record QuotaRule(String pattern, long limit, BitSet mask) {}

    public static final class Snapshot {
        final DefaultMode defaultMode;
        final EvaluationMode evaluationMode;
        final boolean auditMode;
        final CustomNotReadyPolicy customNotReady;
        final String feedbackMessage;
        final String feedbackType;
        final String feedbackSound;
        final int feedbackCooldownTicks;
        final Map<String, List<String>> customGroups;
        final Map<String, Map<BlockRuleAction, CompiledRule>> presets;
        final Map<BlockRuleAction, CompiledRule> globalDefaults;
        final Map<String, Map<BlockRuleAction, CompiledRule>> worldRules;
        final Map<String, Map<BlockRuleAction, CompiledRule>> typeRules;
        final Map<LandRole, Map<BlockRuleAction, CompiledRule>> roleRules;
        final Map<String, Map<BlockRuleAction, CompiledRule>> landRules;
        final Map<String, Map<BlockRuleAction, CompiledRule>> landRestrictions;
        final List<QuotaRule> quotaRules;
        final List<String> compileWarnings;

        Snapshot(DefaultMode defaultMode, EvaluationMode evaluationMode, boolean auditMode,
                 CustomNotReadyPolicy customNotReady, String feedbackMessage, String feedbackType,
                 String feedbackSound, int feedbackCooldownTicks,
                 Map<String, List<String>> customGroups,
                 Map<String, Map<BlockRuleAction, CompiledRule>> presets,
                 Map<BlockRuleAction, CompiledRule> globalDefaults,
                 Map<String, Map<BlockRuleAction, CompiledRule>> worldRules,
                 Map<String, Map<BlockRuleAction, CompiledRule>> typeRules,
                 Map<LandRole, Map<BlockRuleAction, CompiledRule>> roleRules,
                 Map<String, Map<BlockRuleAction, CompiledRule>> landRules,
                 Map<String, Map<BlockRuleAction, CompiledRule>> landRestrictions,
                 List<QuotaRule> quotaRules,
                 List<String> compileWarnings) {
            this.defaultMode = defaultMode;
            this.evaluationMode = evaluationMode;
            this.auditMode = auditMode;
            this.customNotReady = customNotReady;
            this.feedbackMessage = feedbackMessage;
            this.feedbackType = feedbackType;
            this.feedbackSound = feedbackSound;
            this.feedbackCooldownTicks = feedbackCooldownTicks;
            this.customGroups = customGroups;
            this.presets = presets;
            this.globalDefaults = globalDefaults;
            this.worldRules = worldRules;
            this.typeRules = typeRules;
            this.roleRules = roleRules;
            this.landRules = landRules;
            this.landRestrictions = landRestrictions;
            this.quotaRules = quotaRules;
            this.compileWarnings = compileWarnings;
        }
    }

    private record CacheKey(String landId, String worldName, String typeId, LandRole role, BlockRuleAction action, int keyId) {}

    private final BlockKeyRegistry keyRegistry;
    private final ProviderRegistry providerRegistry;
    private final PatternParser parser;
    private final Logger logger;
    private volatile Snapshot snapshot;
    private volatile boolean auditModeOverride;
    private final Cache<CacheKey, BlockRuleDecision> decisionCache;
    private final Map<String, Map<Integer, AtomicLong>> counters = new ConcurrentHashMap<>();
    private volatile Function<String, String> landTypeLookup = id -> "residential";
    private volatile Function<String, String> landWorldLookup = id -> "world";
    private volatile java.util.function.Supplier<YamlConfiguration> configSupplier;
    private volatile java.util.function.Supplier<Map<String, YamlConfiguration>> landTypeConfigSupplier;
    private volatile java.util.function.Supplier<Map<String, String>> dbLandRulesSupplier = Map::of;

    public BlockRulesService(BlockKeyRegistry keyRegistry, ProviderRegistry providerRegistry, Logger logger) {
        this.keyRegistry = keyRegistry;
        this.providerRegistry = providerRegistry;
        this.parser = new PatternParser(keyRegistry, providerRegistry);
        this.logger = logger;
        this.decisionCache = Caffeine.newBuilder()
                .recordStats()
                .maximumSize(50_000)
                .expireAfterWrite(Duration.ofMinutes(5))
                .build();
        this.snapshot = emptySnapshot();
        providerRegistry.onReload(this::reloadSync);
    }

    public void configureSources(
            java.util.function.Supplier<YamlConfiguration> configSupplier,
            java.util.function.Supplier<Map<String, YamlConfiguration>> landTypeConfigSupplier,
            java.util.function.Supplier<Map<String, String>> dbLandRulesSupplier,
            Function<String, String> landTypeLookup,
            Function<String, String> landWorldLookup) {
        this.configSupplier = configSupplier;
        this.landTypeConfigSupplier = landTypeConfigSupplier;
        this.dbLandRulesSupplier = dbLandRulesSupplier;
        this.landTypeLookup = landTypeLookup;
        this.landWorldLookup = landWorldLookup;
    }

    @Override
    public CompletableFuture<Boolean> reload() {
        return CompletableFuture.supplyAsync(this::reloadSync);
    }

    public boolean reloadSync() {
        if (configSupplier == null) return true;
        try {
            YamlConfiguration root = configSupplier.get();
            Snapshot compiled = compile(root,
                    landTypeConfigSupplier == null ? Map.of() : landTypeConfigSupplier.get(),
                    dbLandRulesSupplier == null ? Map.of() : dbLandRulesSupplier.get());
            snapshot = compiled;
            auditModeOverride = compiled.auditMode;
            decisionCache.invalidateAll();
            for (String warning : compiled.compileWarnings) {
                logger.warning("[BlockRules] " + warning);
            }
            return true;
        } catch (Exception exception) {
            logger.severe("Failed to reload BlockRules (keeping previous snapshot): " + exception.getMessage());
            return false;
        }
    }

    public Snapshot compile(YamlConfiguration root, Map<String, YamlConfiguration> landTypeConfigs,
                            Map<String, String> dbLandRulesJson) {
        ConfigurationSection sec = root.getConfigurationSection("block-rules");
        if (sec == null) sec = root;

        DefaultMode defaultMode = parseEnum(sec.getString("default-mode", "INHERIT"), DefaultMode.INHERIT);
        EvaluationMode evalMode = parseEnum(sec.getString("evaluation", "FIRST_MATCH"), EvaluationMode.FIRST_MATCH);
        boolean audit = sec.getBoolean("audit-mode", false);
        CustomNotReadyPolicy notReady = parseEnum(sec.getString("custom-not-ready", "FAIL_CLOSED"),
                CustomNotReadyPolicy.FAIL_CLOSED);

        Set<BlockKeyKind> starIncludes = EnumSet.noneOf(BlockKeyKind.class);
        for (String s : sec.getStringList("star-includes")) {
            try {
                starIncludes.add(BlockKeyKind.valueOf(s.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {}
        }
        if (starIncludes.isEmpty()) {
            starIncludes.add(BlockKeyKind.VANILLA);
            starIncludes.add(BlockKeyKind.CUSTOM_BLOCK);
        }

        boolean allowRegex = sec.getBoolean("allow-regex", false);
        int maxPatterns = sec.getInt("limits-of-complexity.max-patterns-per-list", 200);
        int maxDepth = sec.getInt("limits-of-complexity.max-group-depth", 5);
        PatternParser.Options options = new PatternParser.Options(starIncludes, allowRegex, maxPatterns, maxDepth);

        List<String> warnings = new ArrayList<>();
        Map<String, List<String>> customGroups = new LinkedHashMap<>();
        ConfigurationSection groupsSec = sec.getConfigurationSection("groups");
        if (groupsSec != null) {
            for (String groupKey : groupsSec.getKeys(false)) {
                customGroups.put(groupKey.toLowerCase(Locale.ROOT), groupsSec.getStringList(groupKey));
            }
        }

        Map<String, Map<BlockRuleAction, CompiledRule>> presets = new LinkedHashMap<>();
        ConfigurationSection presetsSec = sec.getConfigurationSection("presets");
        if (presetsSec != null) {
            for (String presetName : presetsSec.getKeys(false)) {
                ConfigurationSection pSec = presetsSec.getConfigurationSection(presetName);
                if (pSec == null) continue;
                Map<BlockRuleAction, CompiledRule> map = new EnumMap<>(BlockRuleAction.class);
                for (String actionKey : pSec.getKeys(false)) {
                    try {
                        BlockRuleAction action = BlockRuleAction.fromConfigKey(actionKey);
                        String raw = pSec.getString(actionKey, "");
                        List<String> list = raw == null || raw.isBlank()
                                ? List.of() : List.of(raw.split("\\s*,\\s*"));
                        PatternParser.CompileResult res = parser.compileList(
                                "block-rules.presets." + presetName + "." + actionKey, list, customGroups, options);
                        warnings.addAll(res.warnings());
                        map.put(action, new CompiledRule(Mode.WHITELIST, res.positiveMask(), res.negativeMask(),
                                "preset:" + presetName + "." + actionKey, res.conditionals()));
                    } catch (IllegalArgumentException ignored) {
                        warnings.add("block-rules.presets." + presetName + ": unknown action " + actionKey);
                    }
                }
                presets.put(presetName.toLowerCase(Locale.ROOT), map);
            }
        }

        Map<BlockRuleAction, CompiledRule> globalDefaults = compileActionSection(
                "settings/block-rules.yml -> block-rules.default", sec.getConfigurationSection("default"),
                customGroups, options, warnings, "global");

        Map<String, Map<BlockRuleAction, CompiledRule>> worldRules = new HashMap<>();
        ConfigurationSection worldsSec = sec.getConfigurationSection("worlds");
        if (worldsSec != null) {
            for (String world : worldsSec.getKeys(false)) {
                worldRules.put(world, compileActionSection(
                        "block-rules.worlds." + world, worldsSec.getConfigurationSection(world),
                        customGroups, options, warnings, "world:" + world));
            }
        }

        Map<LandRole, Map<BlockRuleAction, CompiledRule>> roleRules = new EnumMap<>(LandRole.class);
        ConfigurationSection rolesSec = sec.getConfigurationSection("roles");
        if (rolesSec != null) {
            for (String roleKey : rolesSec.getKeys(false)) {
                try {
                    LandRole role = LandRole.valueOf(roleKey.trim().toUpperCase(Locale.ROOT));
                    roleRules.put(role, compileActionSection(
                            "block-rules.roles." + roleKey, rolesSec.getConfigurationSection(roleKey),
                            customGroups, options, warnings, "role:" + role.name()));
                } catch (IllegalArgumentException ignored) {
                    warnings.add("block-rules.roles: unknown role " + roleKey);
                }
            }
        }

        Map<String, Map<BlockRuleAction, CompiledRule>> typeRules = new HashMap<>();
        if (landTypeConfigs != null) {
            for (Map.Entry<String, YamlConfiguration> entry : landTypeConfigs.entrySet()) {
                String typeId = entry.getKey().toLowerCase(Locale.ROOT);
                YamlConfiguration yml = entry.getValue();
                Map<BlockRuleAction, CompiledRule> map = new EnumMap<>(BlockRuleAction.class);
                String preset = yml.getString("block-preset");
                if (preset != null && presets.containsKey(preset.toLowerCase(Locale.ROOT))) {
                    map.putAll(presets.get(preset.toLowerCase(Locale.ROOT)));
                }
                ConfigurationSection brSec = yml.getConfigurationSection("block-rules");
                if (brSec != null) {
                    map.putAll(compileActionSection("land-types/" + typeId + ".yml -> block-rules",
                            brSec, customGroups, options, warnings, "type:" + typeId));
                }
                if (!map.isEmpty()) typeRules.put(typeId, map);
            }
        }

        Map<String, Map<BlockRuleAction, CompiledRule>> landRules = new HashMap<>();
        Map<String, Map<BlockRuleAction, CompiledRule>> landRestrictions = new HashMap<>();
        if (dbLandRulesJson != null) {
            for (Map.Entry<String, String> entry : dbLandRulesJson.entrySet()) {
                Map<BlockRuleAction, CompiledRule> compiledRestrictions = new EnumMap<>(BlockRuleAction.class);
                Map<BlockRuleAction, CompiledRule> compiledLand = compileLandRulesJson(
                        entry.getKey(), entry.getValue(), customGroups, presets, options, warnings,
                        compiledRestrictions);
                if (!compiledLand.isEmpty()) {
                    landRules.put(entry.getKey().toLowerCase(Locale.ROOT), compiledLand);
                }
                if (!compiledRestrictions.isEmpty()) {
                    landRestrictions.put(entry.getKey().toLowerCase(Locale.ROOT), compiledRestrictions);
                }
            }
        }

        List<QuotaRule> quotaRules = new ArrayList<>();
        ConfigurationSection quotaSec = sec.getConfigurationSection("limits.per-land");
        if (quotaSec != null) {
            for (String pattern : quotaSec.getKeys(false)) {
                long limit = quotaSec.getLong(pattern);
                PatternParser.CompileResult res = parser.compileList(
                        "block-rules.limits.per-land." + pattern, List.of(pattern), customGroups, options);
                warnings.addAll(res.warnings());
                quotaRules.add(new QuotaRule(pattern, limit, res.positiveMask()));
            }
        }

        String fbMsg = sec.getString("feedback.message", "@blocks.denied");
        String fbType = sec.getString("feedback.type", "ACTIONBAR");
        String fbSound = sec.getString("feedback.sound", "ENTITY_VILLAGER_NO");
        int fbCooldown = sec.getInt("feedback.cooldown-ticks", 20);

        return new Snapshot(defaultMode, evalMode, audit, notReady, fbMsg, fbType, fbSound, fbCooldown,
                customGroups, presets, globalDefaults, worldRules, typeRules, roleRules, landRules, landRestrictions,
                List.copyOf(quotaRules), List.copyOf(warnings));
    }

    private Map<BlockRuleAction, CompiledRule> compileActionSection(
            String pathPrefix, ConfigurationSection section,
            Map<String, List<String>> customGroups, PatternParser.Options options,
            List<String> warnings, String sourceLabel) {
        Map<BlockRuleAction, CompiledRule> compiled = new EnumMap<>(BlockRuleAction.class);
        if (section == null) return compiled;
        for (String actionKey : section.getKeys(false)) {
            if (actionKey.equalsIgnoreCase("preset") || actionKey.equalsIgnoreCase("restrict")) {
                continue;
            }
            BlockRuleAction action;
            try {
                action = BlockRuleAction.fromConfigKey(actionKey);
            } catch (IllegalArgumentException exception) {
                warnings.add(pathPrefix + "." + actionKey + ": unknown action");
                continue;
            }
            ConfigurationSection actionSec = section.getConfigurationSection(actionKey);
            if (actionSec == null) continue;
            Mode mode = parseEnum(actionSec.getString("mode", "BLACKLIST"), Mode.BLACKLIST);
            List<String> list = actionSec.getStringList("list");
            if (mode == Mode.WHITELIST && list.isEmpty()) {
                logger.info("[BlockRules] " + pathPrefix + "." + actionKey + " is an empty WHITELIST (denies all).");
            }
            PatternParser.CompileResult res = parser.compileList(pathPrefix + "." + actionKey + ".list",
                    list, customGroups, options);
            warnings.addAll(res.warnings());
            compiled.put(action, new CompiledRule(mode, res.positiveMask(), res.negativeMask(),
                    sourceLabel + "." + actionKey, res.conditionals()));
        }
        return compiled;
    }

    private Map<BlockRuleAction, CompiledRule> compileLandRulesJson(
            String landId, String serializedRules, Map<String, List<String>> customGroups,
            Map<String, Map<BlockRuleAction, CompiledRule>> presets, PatternParser.Options options,
            List<String> warnings, Map<BlockRuleAction, CompiledRule> restrictions) {
        Map<BlockRuleAction, CompiledRule> map = new EnumMap<>(BlockRuleAction.class);
        if (serializedRules == null || serializedRules.isBlank()) return map;
        // Supports YAML/simple-key format stored in land_block_rules.patterns_json
        YamlConfiguration yml = new YamlConfiguration();
        try {
            yml.loadFromString(serializedRules);
        } catch (Exception exception) {
            warnings.add("DB land_block_rules[" + landId + "]: malformed rule text");
            return map;
        }
        String preset = yml.getString("preset");
        if (preset != null && presets.containsKey(preset.toLowerCase(Locale.ROOT))) {
            map.putAll(presets.get(preset.toLowerCase(Locale.ROOT)));
        }
        map.putAll(compileActionSection("land[" + landId + "]", yml, customGroups, options, warnings,
                "land:" + landId));
        ConfigurationSection restrictionSection = yml.getConfigurationSection("restrict");
        if (restrictionSection != null) {
            for (String actionKey : restrictionSection.getKeys(false)) {
                BlockRuleAction action;
                try {
                    action = BlockRuleAction.fromConfigKey(actionKey);
                } catch (IllegalArgumentException exception) {
                    warnings.add("DB land_block_rules[" + landId + "].restrict: unknown action " + actionKey);
                    continue;
                }
                List<String> patterns = restrictionSection.getStringList(actionKey);
                if (patterns.isEmpty()) continue;
                PatternParser.CompileResult result = parser.compileList(
                        "DB land_block_rules[" + landId + "].restrict." + actionKey,
                        patterns, customGroups, options);
                warnings.addAll(result.warnings());
                restrictions.put(action, new CompiledRule(Mode.RESTRICT, result.positiveMask(),
                        result.negativeMask(), "land:" + landId + ".restrict." + actionKey,
                        result.conditionals()));
            }
        }
        return map;
    }

    @Override
    public BlockRuleDecision evaluate(UUID player, String landId, LandRole role,
                                      BlockRuleAction action, BlockKey blockKey) {
        Snapshot snap = snapshot;
        boolean audit = auditModeOverride;

        // Custom content readiness guard
        if (blockKey.kind() != BlockKeyKind.VANILLA) {
            ProviderRegistry.LifecycleState state = providerRegistry.stateOf(blockKey.namespace());
            if (state == ProviderRegistry.LifecycleState.PENDING && snap.customNotReady == CustomNotReadyPolicy.FAIL_CLOSED) {
                return BlockRuleDecision.deny("provider:" + blockKey.namespace(), "custom content provider not ready", audit);
            }
        }

        int keyId = keyRegistry.idOf(blockKey);
        String id = landId == null ? "" : landId.toLowerCase(Locale.ROOT);
        String typeId = landTypeLookup.apply(id);
        String worldName = landWorldLookup.apply(id);
        CacheKey cacheKey = new CacheKey(id, worldName, typeId, role, action, keyId);
        BlockRuleDecision cached = decisionCache.getIfPresent(cacheKey);
        if (cached != null) return cached;

        List<CompiledRule> chain = collectScopeChain(snap, id, role, typeId, worldName, action);
        CompiledRule landRestriction = Optional.ofNullable(snap.landRestrictions.get(id))
                .map(rules -> rules.get(action)).orElse(null);
        BlockRuleDecision decision = landRestriction != null && landRestriction.matches(keyId)
                ? BlockRuleDecision.deny(landRestriction.source(), "matched restrictive land rule", audit)
                : evaluateChain(snap, chain, keyId, audit);
        decisionCache.put(cacheKey, decision);
        return decision;
    }

    public BlockRuleDecision checkQuotaOnPlace(String landId, BlockKey blockKey) {
        Snapshot snap = snapshot;
        if (snap.quotaRules.isEmpty()) return BlockRuleDecision.allow("quota", "none");
        int keyId = keyRegistry.idOf(blockKey);
        String id = landId.toLowerCase(Locale.ROOT);
        Map<Integer, AtomicLong> landCounters = counters.getOrDefault(id, Map.of());
        for (QuotaRule quota : snap.quotaRules) {
            if (!quota.mask().get(keyId)) continue;
            long current = 0;
            for (int bit = quota.mask().nextSetBit(0); bit >= 0; bit = quota.mask().nextSetBit(bit + 1)) {
                AtomicLong cnt = landCounters.get(bit);
                if (cnt != null) current += cnt.get();
            }
            if (current >= quota.limit()) {
                return BlockRuleDecision.deny("quota:" + quota.pattern(),
                        "quota limit " + quota.limit() + " reached", auditModeOverride);
            }
        }
        return BlockRuleDecision.allow("quota", "within limit");
    }

    public void incrementCounter(String landId, BlockKey blockKey, long delta) {
        int keyId = keyRegistry.idOf(blockKey);
        String id = landId.toLowerCase(Locale.ROOT);
        counters.computeIfAbsent(id, ignored -> new ConcurrentHashMap<>())
                .computeIfAbsent(keyId, ignored -> new AtomicLong())
                .updateAndGet(cur -> Math.max(0L, cur + delta));
    }

    public void replaceCounters(String landId, Map<BlockKey, Long> counts) {
        String id = landId.toLowerCase(Locale.ROOT);
        Map<Integer, AtomicLong> next = new ConcurrentHashMap<>();
        counts.forEach((k, v) -> {
            if (v > 0) next.put(keyRegistry.idOf(k), new AtomicLong(v));
        });
        counters.put(id, next);
    }

    public Map<String, Long> snapshotCountersForStorage(String landId) {
        Map<Integer, AtomicLong> map = counters.get(landId.toLowerCase(Locale.ROOT));
        if (map == null) return Map.of();
        Map<String, Long> out = new HashMap<>();
        map.forEach((keyId, cnt) -> {
            if (cnt.get() > 0) {
                keyRegistry.getById(keyId).ifPresent(k -> out.put(k.toString(), cnt.get()));
            }
        });
        return out;
    }

    public void loadCountersFromStorage(Map<String, Map<String, Long>> stored) {
        counters.clear();
        if (stored == null) return;
        stored.forEach((landId, map) -> {
            Map<Integer, AtomicLong> landMap = new ConcurrentHashMap<>();
            map.forEach((rawKey, amount) -> {
                try {
                    BlockKey key = BlockKey.parse(rawKey, BlockKeyKind.CUSTOM_BLOCK);
                    landMap.put(keyRegistry.idOf(key), new AtomicLong(amount));
                } catch (IllegalArgumentException ignored) {}
            });
            counters.put(landId.toLowerCase(Locale.ROOT), landMap);
        });
    }

    public PatternParser.CompileResult testPattern(String pattern) {
        Snapshot snap = snapshot;
        return parser.compileList("test", List.of(pattern), snap.customGroups, PatternParser.Options.defaults());
    }

    public boolean toggleAuditMode() {
        auditModeOverride = !auditModeOverride;
        decisionCache.invalidateAll();
        return auditModeOverride;
    }

    public boolean isAuditMode() {
        return auditModeOverride;
    }

    public boolean hasPreset(String preset) {
        return preset != null && snapshot.presets.containsKey(preset.trim().toLowerCase(Locale.ROOT));
    }

    public Snapshot currentSnapshot() {
        return snapshot;
    }

    public void invalidateCache() {
        decisionCache.invalidateAll();
    }

    public CacheStats cacheStats() {
        return decisionCache.stats();
    }

    public CacheMetrics cacheMetrics() {
        CacheStats stats = decisionCache.stats();
        return new CacheMetrics(stats.hitRate(), stats.hitCount(), stats.requestCount());
    }

    public Set<String> customGroupNames() {
        return Set.copyOf(snapshot.customGroups.keySet());
    }

    private List<CompiledRule> collectScopeChain(Snapshot snap, String landId, LandRole role,
                                                 String typeId, String worldName, BlockRuleAction action) {
        List<CompiledRule> chain = new ArrayList<>(5);
        addIfPresent(chain, snap.landRules.get(landId), action);
        if (role != null) addIfPresent(chain, snap.roleRules.get(role), action);
        if (typeId != null) addIfPresent(chain, snap.typeRules.get(typeId.toLowerCase(Locale.ROOT)), action);
        if (worldName != null) addIfPresent(chain, snap.worldRules.get(worldName), action);
        addIfPresent(chain, snap.globalDefaults, action);
        return chain;
    }

    private void addIfPresent(List<CompiledRule> chain, Map<BlockRuleAction, CompiledRule> map, BlockRuleAction action) {
        if (map != null && map.containsKey(action)) {
            chain.add(map.get(action));
        }
    }

    private BlockRuleDecision evaluateChain(Snapshot snap, List<CompiledRule> chain, int keyId, boolean audit) {
        for (CompiledRule rule : chain) {
            if (rule.mode() == Mode.RESTRICT && rule.matches(keyId)) {
                return BlockRuleDecision.deny(rule.source(), "matched restrictive rule", audit);
            }
        }
        List<CompiledRule> baseRules = chain.stream()
                .filter(rule -> rule.mode() != Mode.RESTRICT)
                .toList();
        if (baseRules.isEmpty()) {
            return snap.defaultMode == DefaultMode.DENY_ALL
                    ? BlockRuleDecision.deny("default-mode", "DENY_ALL", audit)
                    : BlockRuleDecision.allow("default-mode", snap.defaultMode.name());
        }
        if (snap.evaluationMode == EvaluationMode.DENY_OVERRIDES) {
            for (CompiledRule rule : baseRules) {
                boolean match = rule.matches(keyId);
                if (rule.mode() == Mode.BLACKLIST && match) {
                    return BlockRuleDecision.deny(rule.source(), "matched blacklist", audit);
                }
                if (rule.mode() == Mode.WHITELIST && !match) {
                    return BlockRuleDecision.deny(rule.source(), "not in whitelist", audit);
                }
            }
            return BlockRuleDecision.allow(baseRules.get(0).source(), "allowed by all scopes");
        }
        // FIRST_MATCH: highest-priority scope that defines this action decides
        CompiledRule top = baseRules.get(0);
        boolean match = top.matches(keyId);
        if (top.mode() == Mode.WHITELIST) {
            return match
                    ? BlockRuleDecision.allow(top.source(), "matched whitelist")
                    : BlockRuleDecision.deny(top.source(), "not in whitelist", audit);
        } else {
            return match
                    ? BlockRuleDecision.deny(top.source(), "matched blacklist", audit)
                    : BlockRuleDecision.allow(top.source(), "not in blacklist");
        }
    }

    private static <E extends Enum<E>> E parseEnum(String value, E fallback) {
        if (value == null) return fallback;
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return fallback;
        }
    }

    private static Snapshot emptySnapshot() {
        return new Snapshot(DefaultMode.INHERIT, EvaluationMode.FIRST_MATCH, false,
                CustomNotReadyPolicy.FAIL_CLOSED, "@blocks.denied", "ACTIONBAR", "ENTITY_VILLAGER_NO",
                20, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(), List.of());
    }
}
