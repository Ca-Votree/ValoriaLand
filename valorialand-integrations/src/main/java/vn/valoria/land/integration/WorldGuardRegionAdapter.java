package vn.valoria.land.integration;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector2;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.domains.DefaultDomain;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedCuboidRegion;
import com.sk89q.worldguard.protection.regions.ProtectedPolygonalRegion;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** WorldGuard 7 region operations for regions whose ownership is verified by platform mapping. */
public final class WorldGuardRegionAdapter {
    public enum Shape {
        RECTANGLE,
        POLYGON
    }

    public record Point(int x, int z) {
    }

    public record Definition(
            String regionId,
            Shape shape,
            int minX,
            int maxX,
            int minY,
            int maxY,
            int minZ,
            int maxZ,
            List<Point> points,
            UUID owner,
            Set<UUID> members,
            Map<String, String> flags
    ) {
        public Definition {
            Objects.requireNonNull(regionId, "regionId");
            Objects.requireNonNull(shape, "shape");
            points = List.copyOf(points);
            members = Set.copyOf(members);
            flags = Map.copyOf(flags);
            if (minX > maxX || minY > maxY || minZ > maxZ) {
                throw new IllegalArgumentException("Invalid region bounds");
            }
            if (shape == Shape.POLYGON && points.size() < 3) {
                throw new IllegalArgumentException("A polygon requires at least three points");
            }
        }
    }

    private static final String OWNED_REGION_PREFIX = "valoria_land_";
    private static final Map<String, StateFlag> SUPPORTED_FLAGS = Map.ofEntries(
            Map.entry("build", Flags.BUILD),
            Map.entry("block-break", Flags.BLOCK_BREAK),
            Map.entry("block-place", Flags.BLOCK_PLACE),
            Map.entry("interact", Flags.INTERACT),
            Map.entry("chest-access", Flags.CHEST_ACCESS),
            Map.entry("mob-spawning", Flags.MOB_SPAWNING),
            Map.entry("pvp", Flags.PVP),
            Map.entry("tnt", Flags.TNT),
            Map.entry("creeper-explosion", Flags.CREEPER_EXPLOSION),
            Map.entry("fire-spread", Flags.FIRE_SPREAD),
            Map.entry("lava-flow", Flags.LAVA_FLOW),
            Map.entry("enderpearl", Flags.ENDERPEARL),
            Map.entry("entry", Flags.ENTRY)
    );

    public void createOrUpdate(World world, Definition definition, boolean mappingOwned)
            throws Exception {
        validateRegionId(definition.regionId());
        RegionManager manager = getManager(world);
        ProtectedRegion existing = manager.getRegion(definition.regionId());
        if (existing != null && !mappingOwned) {
            throw new RegionCollisionException(definition.regionId());
        }
        if (existing != null && !definition.regionId().startsWith(OWNED_REGION_PREFIX)) {
            throw new IllegalArgumentException("Refusing to edit a region outside the ValoriaLand namespace");
        }

        ProtectedRegion region = existing == null ? createRegion(definition) : existing;
        if (existing != null) {
            updateGeometry(region, definition);
        }
        applyDomain(region, definition.owner(), definition.members());
        applyFlags(region, definition.flags());
        if (existing == null) {
            manager.addRegion(region);
        }
        if (!manager.saveChanges()) {
            throw new IllegalStateException("WorldGuard did not persist region " + definition.regionId());
        }
    }

    public boolean delete(World world, String regionId, boolean mappingOwned) throws Exception {
        validateRegionId(regionId);
        if (!mappingOwned || !regionId.startsWith(OWNED_REGION_PREFIX)) {
            throw new IllegalArgumentException("Refusing to delete an unmapped/non-ValoriaLand region");
        }
        RegionManager manager = getManager(world);
        if (manager.getRegion(regionId) == null) return false;
        manager.removeRegion(regionId);
        if (!manager.saveChanges()) {
            throw new IllegalStateException("WorldGuard did not persist region removal " + regionId);
        }
        return true;
    }

    public boolean exists(World world, String regionId) {
        validateRegionId(regionId);
        return getManager(world).hasRegion(regionId);
    }

    public boolean matches(World world, Definition definition) {
        validateRegionId(definition.regionId());
        ProtectedRegion region = getManager(world).getRegion(definition.regionId());
        if (region == null || !matchesGeometry(region, definition)) return false;
        Set<UUID> owners = definition.owner() == null ? Set.of() : Set.of(definition.owner());
        if (!region.getOwners().getUniqueIds().equals(owners)
                || !region.getMembers().getUniqueIds().equals(definition.members())) return false;
        Map<StateFlag, StateFlag.State> expectedFlags = resolveFlags(definition.flags());
        for (Map.Entry<String, StateFlag> entry : SUPPORTED_FLAGS.entrySet()) {
            StateFlag.State expected = expectedFlags.get(entry.getValue());
            if (!Objects.equals(region.getFlag(entry.getValue()), expected)) return false;
        }
        return true;
    }

    public String fingerprint(Definition definition) {
        StringBuilder state = new StringBuilder();
        state.append(definition.shape()).append('|')
                .append(definition.minX()).append('|').append(definition.maxX()).append('|')
                .append(definition.minY()).append('|').append(definition.maxY()).append('|')
                .append(definition.minZ()).append('|').append(definition.maxZ()).append('|');
        definition.points().forEach(point -> state.append(point.x()).append(',').append(point.z()).append(';'));
        state.append('|');
        definition.members().stream().map(UUID::toString).sorted()
                .forEach(member -> state.append(member).append(';'));
        state.append('|');
        if (definition.owner() != null) state.append(definition.owner());
        state.append(';').append('|');
        Map<StateFlag, StateFlag.State> flags = resolveFlags(definition.flags());
        SUPPORTED_FLAGS.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> state.append(entry.getKey()).append('=')
                        .append(flags.get(entry.getValue())).append(';'));
        return digest(state.toString());
    }

    public String fingerprint(World world, String regionId) {
        validateRegionId(regionId);
        ProtectedRegion region = getManager(world).getRegion(regionId);
        if (region == null) return "";
        String shape = region.getType() == com.sk89q.worldguard.protection.regions.RegionType.CUBOID
                ? Shape.RECTANGLE.name() : Shape.POLYGON.name();
        StringBuilder state = new StringBuilder(shape).append('|')
                .append(region.getMinimumPoint().x()).append('|').append(region.getMaximumPoint().x()).append('|')
                .append(region.getMinimumPoint().y()).append('|').append(region.getMaximumPoint().y()).append('|')
                .append(region.getMinimumPoint().z()).append('|').append(region.getMaximumPoint().z()).append('|');
        region.getPoints().forEach(point -> state.append(point.x()).append(',').append(point.z()).append(';'));
        state.append('|');
        region.getMembers().getUniqueIds().stream().map(UUID::toString).sorted()
                .forEach(member -> state.append(member).append(';'));
        state.append('|');
        region.getOwners().getUniqueIds().stream().map(UUID::toString).sorted()
                .forEach(owner -> state.append(owner).append(';'));
        if (region.getOwners().getUniqueIds().isEmpty()) state.append(';');
        state.append('|');
        SUPPORTED_FLAGS.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> state.append(entry.getKey()).append('=')
                        .append(region.getFlag(entry.getValue())).append(';'));
        return digest(state.toString());
    }

    private RegionManager getManager(World world) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("WorldGuard access must run on the server thread");
        }
        Objects.requireNonNull(world, "world");
        RegionManager manager = WorldGuard.getInstance().getPlatform().getRegionContainer()
                .get(BukkitAdapter.adapt(world));
        if (manager == null) {
            throw new IllegalStateException("WorldGuard has no loaded region manager for " + world.getName());
        }
        return manager;
    }

    private ProtectedRegion createRegion(Definition definition) {
        if (definition.shape() == Shape.RECTANGLE) {
            return new ProtectedCuboidRegion(definition.regionId(),
                    BlockVector3.at(definition.minX(), definition.minY(), definition.minZ()),
                    BlockVector3.at(definition.maxX(), definition.maxY(), definition.maxZ()));
        }
        List<BlockVector2> points = definition.points().stream()
                .map(point -> BlockVector2.at(point.x(), point.z())).toList();
        return new ProtectedPolygonalRegion(definition.regionId(), points,
                definition.minY(), definition.maxY());
    }

    private void updateGeometry(ProtectedRegion region, Definition definition) {
        ProtectedRegion replacement = createRegion(definition);
        region.copyFrom(replacement);
    }

    private void applyDomain(ProtectedRegion region, UUID owner, Set<UUID> members) {
        DefaultDomain owners = new DefaultDomain();
        if (owner != null) owners.addPlayer(owner);
        DefaultDomain memberDomain = new DefaultDomain();
        members.forEach(memberDomain::addPlayer);
        region.setOwners(owners);
        region.setMembers(memberDomain);
    }

    private void applyFlags(ProtectedRegion region, Map<String, String> configuredFlags) {
        Map<StateFlag, StateFlag.State> parsed = resolveFlags(configuredFlags);
        Map<com.sk89q.worldguard.protection.flags.Flag<?>, Object> current =
                new HashMap<>(region.getFlags());
        SUPPORTED_FLAGS.values().forEach(current::remove);
        current.putAll(parsed);
        region.setFlags(current);
    }

    private Map<StateFlag, StateFlag.State> resolveFlags(Map<String, String> configuredFlags) {
        Map<StateFlag, StateFlag.State> parsed = new HashMap<>();
        for (Map.Entry<String, String> entry : configuredFlags.entrySet()) {
            StateFlag flag = SUPPORTED_FLAGS.get(entry.getKey().toLowerCase(java.util.Locale.ROOT));
            if (flag == null) {
                throw new IllegalArgumentException("Unsupported WorldGuard land-type flag: " + entry.getKey());
            }
            StateFlag.State state = switch (entry.getValue().toLowerCase(java.util.Locale.ROOT)) {
                case "allow" -> StateFlag.State.ALLOW;
                case "deny" -> StateFlag.State.DENY;
                default -> throw new IllegalArgumentException(
                        "WorldGuard flag value must be allow or deny: " + entry.getValue());
            };
            parsed.put(flag, state);
        }
        return parsed;
    }

    private boolean matchesGeometry(ProtectedRegion region, Definition definition) {
        if (definition.shape() == Shape.RECTANGLE) {
            return region.getType() == com.sk89q.worldguard.protection.regions.RegionType.CUBOID
                    && region.getMinimumPoint().equals(
                    BlockVector3.at(definition.minX(), definition.minY(), definition.minZ()))
                    && region.getMaximumPoint().equals(
                    BlockVector3.at(definition.maxX(), definition.maxY(), definition.maxZ()));
        }
        if (region.getType() != com.sk89q.worldguard.protection.regions.RegionType.POLYGON) return false;
        List<BlockVector2> expected = definition.points().stream()
                .map(point -> BlockVector2.at(point.x(), point.z())).toList();
        return region.getPoints().equals(expected)
                && region.getMinimumPoint().y() == definition.minY()
                && region.getMaximumPoint().y() == definition.maxY();
    }

    private void validateRegionId(String regionId) {
        if (regionId == null || !regionId.matches("[a-z0-9_]{3,63}")) {
            throw new IllegalArgumentException("Invalid WorldGuard region ID");
        }
    }

    private String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }

    public static final class RegionCollisionException extends Exception {
        public RegionCollisionException(String regionId) {
            super("WorldGuard region ID is already owned by another plugin: " + regionId);
        }
    }

}
