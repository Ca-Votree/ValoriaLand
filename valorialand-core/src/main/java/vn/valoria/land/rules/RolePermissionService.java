package vn.valoria.land.rules;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import vn.valoria.land.api.model.LandPermission;
import vn.valoria.land.api.model.LandRole;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.api.model.LockPhase;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Evaluates Role permissions according to spec section 11 (inheritance, explicit deny, lock phases).
 */
public final class RolePermissionService {
    private volatile Map<LandRole, Set<LandPermission>> roleMatrix = defaultMatrix();
    private volatile boolean retrievalAccess = true;

    public void load(YamlConfiguration protectionConfig) {
        if (protectionConfig == null) return;
        retrievalAccess = protectionConfig.getBoolean("retrieval-access", true);
        ConfigurationSection rolesSec = protectionConfig.getConfigurationSection("roles");
        if (rolesSec == null) return;

        Map<LandRole, List<String>> inherits = new EnumMap<>(LandRole.class);
        Map<LandRole, Set<LandPermission>> direct = new EnumMap<>(LandRole.class);
        for (LandRole role : LandRole.values()) {
            ConfigurationSection sec = rolesSec.getConfigurationSection(role.name());
            if (sec == null) continue;
            inherits.put(role, sec.getStringList("inherits"));
            Set<LandPermission> perms = EnumSet.noneOf(LandPermission.class);
            for (String raw : sec.getStringList("permissions")) {
                try {
                    perms.add(LandPermission.valueOf(raw.trim().toUpperCase(Locale.ROOT)).canonical());
                } catch (IllegalArgumentException ignored) {}
            }
            direct.put(role, perms);
        }

        Map<LandRole, Set<LandPermission>> resolved = new EnumMap<>(LandRole.class);
        for (LandRole role : LandRole.values()) {
            resolved.put(role, resolveRole(role, direct, inherits, new HashSet<>()));
        }
        roleMatrix = resolved;
    }

    private Set<LandPermission> resolveRole(
            LandRole role,
            Map<LandRole, Set<LandPermission>> direct,
            Map<LandRole, List<String>> inherits,
            Set<LandRole> visiting) {
        Set<LandPermission> result = EnumSet.noneOf(LandPermission.class);
        if (!visiting.add(role)) return result;
        Set<LandPermission> own = direct.get(role);
        if (own != null) result.addAll(own);
        for (String parentName : inherits.getOrDefault(role, List.of())) {
            try {
                LandRole parent = LandRole.valueOf(parentName.trim().toUpperCase(Locale.ROOT));
                result.addAll(resolveRole(parent, direct, inherits, visiting));
            } catch (IllegalArgumentException ignored) {}
        }
        visiting.remove(role);
        return Collections.unmodifiableSet(result);
    }

    public boolean hasPermission(
            LandStatus status,
            LockPhase lockPhase,
            LandRole role,
            LandPermission permission,
            boolean hasBypass) {
        if (hasBypass || role == LandRole.ADMIN) return true;
        LandPermission canonical = permission.canonical();

        if (status == LandStatus.DISABLED || status == LandStatus.MAINTENANCE) {
            return false;
        }
        if (status == LandStatus.EXPIRED_LOCKED) {
            if (lockPhase == LockPhase.GRACE && role == LandRole.TENANT && retrievalAccess) {
                return canonical == LandPermission.INTERACT
                        || canonical == LandPermission.CONTAINER
                        || canonical == LandPermission.DOOR;
            }
            return false;
        }

        Set<LandPermission> allowed = roleMatrix.getOrDefault(role, Set.of());
        return allowed.contains(canonical);
    }

    private static Map<LandRole, Set<LandPermission>> defaultMatrix() {
        Map<LandRole, Set<LandPermission>> map = new EnumMap<>(LandRole.class);
        map.put(LandRole.OWNER, EnumSet.allOf(LandPermission.class));
        map.put(LandRole.ADMIN, EnumSet.allOf(LandPermission.class));
        map.put(LandRole.TENANT, EnumSet.of(
                LandPermission.BUILD, LandPermission.BREAK, LandPermission.PLACE,
                LandPermission.INTERACT, LandPermission.CONTAINER, LandPermission.DOOR,
                LandPermission.REDSTONE, LandPermission.ENTITY, LandPermission.BUCKET, LandPermission.TRAMPLE));
        map.put(LandRole.TRUSTED, EnumSet.of(
                LandPermission.BUILD, LandPermission.BREAK, LandPermission.PLACE,
                LandPermission.INTERACT, LandPermission.CONTAINER, LandPermission.DOOR,
                LandPermission.REDSTONE, LandPermission.ENTITY, LandPermission.BUCKET, LandPermission.TRAMPLE));
        map.put(LandRole.MEMBER, EnumSet.of(
                LandPermission.BUILD, LandPermission.BREAK, LandPermission.PLACE,
                LandPermission.INTERACT, LandPermission.CONTAINER, LandPermission.DOOR,
                LandPermission.REDSTONE, LandPermission.BUCKET));
        map.put(LandRole.VISITOR, EnumSet.of(LandPermission.DOOR));
        return map;
    }

    private static final class Collections {
        static <T> Set<T> unmodifiableSet(Set<T> set) {
            return java.util.Collections.unmodifiableSet(set);
        }
    }
}
