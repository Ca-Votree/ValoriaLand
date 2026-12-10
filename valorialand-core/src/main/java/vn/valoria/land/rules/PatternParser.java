package vn.valoria.land.rules;

import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockKeyKind;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Parses and compiles Block Rules pattern strings according to Appendix A (EBNF) into BitSets.
 */
public final class PatternParser {
    public record CompileResult(
            BitSet positiveMask,
            BitSet negativeMask,
            List<ConditionalRule> conditionals,
            List<String> warnings,
            boolean hasOrphanRef,
            boolean hasPendingRef
    ) {}

    public record ConditionalRule(BitSet mask, String conditionExpr, boolean negative) {}

    public record Options(
            Set<BlockKeyKind> starIncludes,
            boolean allowRegex,
            int maxPatternsPerList,
            int maxGroupDepth
    ) {
        public static Options defaults() {
            return new Options(Set.of(BlockKeyKind.VANILLA, BlockKeyKind.CUSTOM_BLOCK), false, 200, 5);
        }
    }

    private final BlockKeyRegistry registry;
    private final ProviderRegistry providers;

    public PatternParser(BlockKeyRegistry registry, ProviderRegistry providers) {
        this.registry = registry;
        this.providers = providers;
    }

    public CompileResult compileList(
            String sourceLocation,
            List<String> entries,
            Map<String, List<String>> customGroups,
            Options options) {
        BitSet positiveMask = new BitSet();
        BitSet negativeMask = new BitSet();
        List<ConditionalRule> conditionals = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        boolean[] flags = new boolean[2]; // [0]=orphan, [1]=pending

        if (entries == null) {
            return new CompileResult(positiveMask, negativeMask, List.of(), List.of(), false, false);
        }
        if (entries.size() > options.maxPatternsPerList()) {
            warnings.add(sourceLocation + ": list exceeds max-patterns-per-list ("
                    + entries.size() + " > " + options.maxPatternsPerList() + ")");
        }

        int limit = Math.min(entries.size(), options.maxPatternsPerList());
        for (int i = 0; i < limit; i++) {
            String raw = entries.get(i);
            if (raw == null || raw.isBlank()) continue;
            String entry = raw.trim();
            String path = sourceLocation + "[" + (i + 1) + "]";

            String conditionExpr = null;
            int condStart = entry.indexOf('[');
            if (condStart >= 0 && entry.endsWith("]")) {
                conditionExpr = entry.substring(condStart + 1, entry.length() - 1).trim();
                entry = entry.substring(0, condStart).trim();
            }

            if (entry.startsWith("!")) {
                String exclList = entry.substring(1);
                for (String excl : exclList.split(",")) {
                    BitSet m = resolveAtom(path, excl.trim(), customGroups, options, new HashSet<>(), 0, warnings, flags);
                    if (conditionExpr != null) {
                        conditionals.add(new ConditionalRule(m, conditionExpr, true));
                    } else {
                        negativeMask.or(m);
                    }
                }
                continue;
            }

            int bang = entry.indexOf('!');
            String posAtom = bang >= 0 ? entry.substring(0, bang).trim() : entry;
            BitSet posSet = resolveAtom(path, posAtom, customGroups, options, new HashSet<>(), 0, warnings, flags);
            if (bang >= 0) {
                String[] exclusions = entry.substring(bang + 1).split(",");
                for (String excl : exclusions) {
                    BitSet exclSet = resolveAtom(path, excl.trim(), customGroups, options, new HashSet<>(), 0, warnings, flags);
                    posSet.andNot(exclSet);
                }
            }
            if (conditionExpr != null) {
                conditionals.add(new ConditionalRule(posSet, conditionExpr, false));
            } else {
                positiveMask.or(posSet);
            }
        }

        return new CompileResult(positiveMask, negativeMask, List.copyOf(conditionals),
                List.copyOf(warnings), flags[0], flags[1]);
    }

    private BitSet resolveAtom(
            String path,
            String atom,
            Map<String, List<String>> customGroups,
            Options options,
            Set<String> visitedGroups,
            int depth,
            List<String> warnings,
            boolean[] flags) {
        BitSet result = new BitSet();
        if (atom.isEmpty()) {
            warnings.add(path + ": empty pattern atom");
            return result;
        }
        String lower = atom.toLowerCase(Locale.ROOT);

        if ("*".equals(lower)) {
            List<BlockKey> all = registry.allKeys();
            for (int i = 0; i < all.size(); i++) {
                if (options.starIncludes().contains(all.get(i).kind())) {
                    result.set(i);
                }
            }
            return result;
        }

        if (lower.startsWith("@")) {
            String groupName = lower.substring(1);
            if (customGroups != null && customGroups.containsKey(groupName)) {
                if (depth >= options.maxGroupDepth()) {
                    warnings.add(path + ": group @" + groupName + " exceeds max-group-depth " + options.maxGroupDepth());
                    return result;
                }
                if (!visitedGroups.add(groupName)) {
                    warnings.add(path + ": circular group reference detected for @" + groupName);
                    return result;
                }
                for (String child : customGroups.get(groupName)) {
                    CompileResult childRes = compileList(path + "->@" + groupName, List.of(child), customGroups,
                            new Options(options.starIncludes(), options.allowRegex(),
                                    options.maxPatternsPerList(), options.maxGroupDepth()));
                    result.or(childRes.positiveMask());
                    result.andNot(childRes.negativeMask());
                    warnings.addAll(childRes.warnings());
                    flags[0] |= childRes.hasOrphanRef();
                    flags[1] |= childRes.hasPendingRef();
                }
                visitedGroups.remove(groupName);
                return result;
            }
            // Check auto-group @provider:ns
            if (groupName.contains(":")) {
                int colon = groupName.indexOf(':');
                String prov = groupName.substring(0, colon);
                String ns = groupName.substring(colon + 1);
                List<BlockKey> all = registry.allKeys();
                for (int i = 0; i < all.size(); i++) {
                    BlockKey k = all.get(i);
                    if (k.namespace().equals(ns) || k.id().startsWith(ns + ":")) {
                        result.set(i);
                    }
                }
                if (providers != null && providers.stateOf(prov) == ProviderRegistry.LifecycleState.PENDING) {
                    flags[1] = true;
                }
                return result;
            }
            BitSet builtin = registry.builtinGroupBitSet(groupName);
            if (builtin.isEmpty() && !registry.knownGroupNames().contains(groupName)) {
                warnings.add(path + ": unknown group '@" + groupName + "'");
            }
            return builtin;
        }

        if (lower.startsWith("#")) {
            BitSet tagSet = registry.tagBitSet(lower);
            if (tagSet.isEmpty()) {
                warnings.add(path + ": tag '" + lower + "' matched 0 blocks");
            }
            return tagSet;
        }

        if (lower.startsWith("re:")) {
            if (!options.allowRegex()) {
                warnings.add(path + ": regex patterns are disabled (allow-regex: false) -> " + atom);
                return result;
            }
            String body = atom.substring(3);
            if (body.length() > 128) {
                warnings.add(path + ": regex pattern too long (>128 chars)");
                return result;
            }
            try {
                Pattern compiled = Pattern.compile(body, Pattern.CASE_INSENSITIVE);
                List<BlockKey> all = registry.allKeys();
                for (int i = 0; i < all.size(); i++) {
                    BlockKey key = all.get(i);
                    if (compiled.matcher(key.canonicalName()).matches() || compiled.matcher(key.id()).matches()) {
                        result.set(i);
                    }
                }
            } catch (PatternSyntaxException exception) {
                warnings.add(path + ": invalid regex '" + body + "': " + exception.getDescription());
            }
            return result;
        }

        BlockKeyKind targetKind = null;
        String matchTarget = lower;
        if (lower.startsWith("furniture:")) {
            targetKind = BlockKeyKind.FURNITURE;
            matchTarget = lower.substring("furniture:".length());
        } else if (lower.startsWith("item:")) {
            targetKind = BlockKeyKind.CUSTOM_ITEM;
            matchTarget = lower.substring("item:".length());
        }

        // Provider reference or vanilla glob
        if (matchTarget.startsWith("itemsadder:") || matchTarget.startsWith("oraxen:")) {
            String providerId = matchTarget.substring(0, matchTarget.indexOf(':'));
            String rest = matchTarget.substring(providerId.length() + 1);
            if (providers != null) {
                ProviderRegistry.LifecycleState state = providers.stateOf(providerId);
                if (state == ProviderRegistry.LifecycleState.PENDING) {
                    flags[1] = true;
                } else if (state == ProviderRegistry.LifecycleState.INACTIVE) {
                    warnings.add(path + ": provider '" + providerId + "' is not installed (pattern INACTIVE)");
                }
            }
            Pattern glob = globToRegex(rest);
            List<BlockKey> all = registry.allKeys();
            for (int i = 0; i < all.size(); i++) {
                BlockKey key = all.get(i);
                if (targetKind != null && key.kind() != targetKind) continue;
                if (key.kind() == BlockKeyKind.VANILLA) continue;
                String candidate = key.namespace() + ":" + key.id();
                if (glob.matcher(candidate).matches() || glob.matcher(key.id()).matches()) {
                    result.set(i);
                }
            }
            if (result.isEmpty() && !rest.contains("*") && providers != null
                    && providers.stateOf(providerId) == ProviderRegistry.LifecycleState.READY) {
                flags[0] = true;
                warnings.add(path + ": custom ID '" + matchTarget + "' not found in ready provider (ORPHAN)");
            }
            return result;
        }

        // Vanilla glob / exact name (with alias support)
        String normalized = matchTarget.startsWith("minecraft:")
                ? matchTarget.substring("minecraft:".length())
                : matchTarget;
        if (!normalized.contains("*")) {
            normalized = registry.resolveAlias(normalized);
        }
        Pattern glob = globToRegex(normalized);
        List<BlockKey> all = registry.allKeys();
        for (int i = 0; i < all.size(); i++) {
            BlockKey key = all.get(i);
            if (targetKind != null && key.kind() != targetKind) continue;
            if (!matchTarget.startsWith("minecraft:") && key.kind() != BlockKeyKind.VANILLA) continue;
            if ("minecraft".equals(key.namespace()) && glob.matcher(key.id()).matches()) {
                result.set(i);
            }
        }
        if (result.isEmpty()) {
            Optional<String> suggestion = registry.suggestClosestKey(normalized);
            warnings.add(path + ": pattern '" + atom + "' matched 0 blocks"
                    + suggestion.map(s -> " (did you mean '" + s + "'?)").orElse(""));
        }
        return result;
    }

    private static Pattern globToRegex(String glob) {
        StringBuilder sb = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                sb.append(".*");
            } else {
                if ("\\.[]{}()+-^$|?".indexOf(c) >= 0) sb.append('\\');
                sb.append(c);
            }
        }
        sb.append('$');
        return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE);
    }
}
