package vn.valoria.land.service;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import vn.valoria.land.api.model.GeometryType;
import vn.valoria.land.api.model.LandGeometry;
import vn.valoria.land.api.model.LandIdValidator;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.database.WorldGuardRegionMapping;
import vn.valoria.land.database.WorldGuardRegionMappingRepository;
import vn.valoria.land.geometry.PolygonGeometry;
import vn.valoria.land.integration.RegionIdCandidates;
import vn.valoria.land.integration.WorldGuardRegionAdapter;
import vn.valoria.land.util.Sync;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Coordinates persisted region ownership with main-thread-only WorldGuard calls. */
public final class WorldGuardLandService {
    public record DebugResult(String landId, String state, String worldName, String regionId) {}

    private record SyncedRegion(WorldGuardRegionMapping mapping, String fingerprint) {}

    private final JavaPlugin plugin;
    private final WorldGuardRegionMappingRepository mappings;
    private final WorldGuardRegionAdapter adapter;
    private final Map<String, CompletableFuture<WorldGuardRegionMapping>> inFlight = new java.util.HashMap<>();
    private final Set<String> unavailableWorlds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private BukkitTask reconcileTask;

    public WorldGuardLandService(JavaPlugin plugin, DatabaseManager database,
                                 WorldGuardRegionAdapter adapter) {
        this.plugin = plugin;
        this.mappings = new WorldGuardRegionMappingRepository(database);
        this.adapter = adapter;
    }

    public CompletableFuture<WorldGuardRegionMapping> synchronizeGeometry(
            String landId, World world, LandGeometry geometry, UUID holder,
            Set<UUID> members, Map<String, String> flags) {
        var bounds = geometry.getBounds();
        WorldGuardRegionAdapter.Shape shape = geometry.getType() == GeometryType.POLYGON
                ? WorldGuardRegionAdapter.Shape.POLYGON : WorldGuardRegionAdapter.Shape.RECTANGLE;
        List<WorldGuardRegionAdapter.Point> points = geometry instanceof PolygonGeometry poly
                ? poly.vertices().stream().map(p -> new WorldGuardRegionAdapter.Point(p.x(), p.z())).toList()
                : List.of();
        WorldGuardRegionAdapter.Definition def = new WorldGuardRegionAdapter.Definition(
                "valoria_land_" + LandIdValidator.normalize(landId),
                shape, bounds.minX(), bounds.maxX(), geometry.getMinY(), geometry.getMaxY(),
                bounds.minZ(), bounds.maxZ(), points, holder, members, flags);
        return synchronize(landId, world, def);
    }

    public synchronized CompletableFuture<WorldGuardRegionMapping> synchronize(
            String landId, World world, WorldGuardRegionAdapter.Definition definition) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("WorldGuard synchronization must be requested on the server thread");
        }
        String normalizedLandId = LandIdValidator.normalize(landId);
        CompletableFuture<WorldGuardRegionMapping> ongoing = inFlight.get(normalizedLandId);
        if (ongoing != null) return ongoing;
        String expectedFingerprint = adapter.fingerprint(definition);
        CompletableFuture<WorldGuardRegionMapping> future = mappings.findByLandId(normalizedLandId)
                .thenCompose(existing -> reserveOrReuse(world, normalizedLandId, existing, expectedFingerprint))
                .thenCompose(mapping -> Sync.main(plugin, () -> {
                    if (!world.getName().equals(mapping.worldName())) {
                        throw new IllegalStateException("Land mapping belongs to another world");
                    }
                    try {
                        boolean exists = adapter.exists(world, mapping.regionId());
                        if (mapping.state() == WorldGuardRegionMapping.State.ACTIVE && exists
                                && (mapping.expectedFingerprint().isBlank()
                                || !mapping.expectedFingerprint().equals(
                                adapter.fingerprint(world, mapping.regionId())))) {
                            throw new IllegalStateException("Mapped region was modified outside ValoriaLand");
                        }
                        adapter.createOrUpdate(world, withRegionId(definition, mapping.regionId()),
                                mapping.state() == WorldGuardRegionMapping.State.ACTIVE);
                        return adapter.fingerprint(world, mapping.regionId());
                    } catch (Exception exception) {
                        throw new IllegalStateException("Could not synchronize WorldGuard region", exception);
                    }
                }).thenApply(fingerprint -> new SyncedRegion(mapping, fingerprint)))
                .thenCompose(synced -> mappings.markActive(normalizedLandId, synced.fingerprint()).thenApply(ignored ->
                        new WorldGuardRegionMapping(synced.mapping().landId(), synced.mapping().worldName(),
                                synced.mapping().regionId(), WorldGuardRegionMapping.State.ACTIVE,
                                synced.fingerprint())));
        inFlight.put(normalizedLandId, future);
        future.whenComplete((result, error) -> {
            synchronized (WorldGuardLandService.this) {
                inFlight.remove(normalizedLandId, future);
            }
        });
        return future;
    }

    public CompletableFuture<Boolean> delete(String landId) {
        String id = LandIdValidator.normalize(landId);
        return mappings.findByLandId(id).thenCompose(found -> {
            WorldGuardRegionMapping mapping = found.orElse(null);
            if (mapping == null) return CompletableFuture.completedFuture(false);
            if (mapping.state() != WorldGuardRegionMapping.State.ACTIVE) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Region mapping is pending and requires reconciliation"));
            }
            return Sync.main(plugin, () -> {
                World world = Bukkit.getWorld(mapping.worldName());
                if (world == null) {
                    throw new IllegalStateException("Mapped world is unavailable: " + mapping.worldName());
                }
                try {
                    if (adapter.exists(world, mapping.regionId())
                            && (mapping.expectedFingerprint().isBlank()
                            || !mapping.expectedFingerprint().equals(
                            adapter.fingerprint(world, mapping.regionId())))) {
                        throw new IllegalStateException("Mapped region was modified outside ValoriaLand");
                    }
                    adapter.delete(world, mapping.regionId(), true);
                } catch (Exception exception) {
                    throw new IllegalStateException("Could not remove mapped WorldGuard region", exception);
                }
                return true;
            }).thenCompose(removed -> mappings.delete(id).thenApply(ignored -> removed));
        });
    }

    public CompletableFuture<DebugResult> debug(String landId) {
        String id = LandIdValidator.normalize(landId);
        return mappings.findByLandId(id).thenCompose(found -> Sync.main(plugin, () -> {
            Optional<WorldGuardRegionMapping> optional = found;
            if (optional.isEmpty()) return new DebugResult(id, "UNMAPPED", "-", "-");
            WorldGuardRegionMapping mapping = optional.get();
            if (unavailableWorlds.contains(mapping.worldName())) {
                return new DebugResult(id, "WORLD_UNAVAILABLE_OR_ORPHAN",
                        mapping.worldName(), mapping.regionId());
            }
            World world = Bukkit.getWorld(mapping.worldName());
            if (world == null) {
                return new DebugResult(id, "WORLD_UNAVAILABLE_OR_ORPHAN", mapping.worldName(), mapping.regionId());
            }
            boolean exists = adapter.exists(world, mapping.regionId());
            String state = mapping.state() == WorldGuardRegionMapping.State.PENDING
                    ? "PENDING" : !exists ? "REGION_MISSING"
                    : mapping.expectedFingerprint().isBlank()
                    || !mapping.expectedFingerprint().equals(adapter.fingerprint(world, mapping.regionId()))
                    ? "REGION_MODIFIED" : "PRESENT";
            return new DebugResult(id, state, mapping.worldName(), mapping.regionId());
        }));
    }

    public void startReconciliation() {
        stopReconciliation();
        reconcile();
        reconcileTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::reconcile,
                20L * 60, 20L * 60 * 5);
    }

    public void stopReconciliation() {
        if (reconcileTask != null) {
            reconcileTask.cancel();
            reconcileTask = null;
        }
    }

    public void reconcileWorld(World world) {
        mappings.findAll().thenCompose(all -> Sync.main(plugin, () -> {
            for (WorldGuardRegionMapping mapping : all) {
                if (mapping.worldName().equals(world.getName())) {
                    reportMapping(world, mapping);
                }
            }
        })).exceptionally(error -> {
            if (plugin.isEnabled()) {
                plugin.getLogger().warning("WorldGuard region reconcile failed: " + error.getMessage());
            }
            return null;
        });
    }

    public void worldUnloaded(World world) {
        unavailableWorlds.add(world.getName());
        plugin.getLogger().info("World " + world.getName()
                + " is unavailable to ValoriaLand; mapped land records remain unchanged.");
    }

    public void worldLoaded(World world) {
        unavailableWorlds.remove(world.getName());
        reconcileWorld(world);
    }

    private void reconcile() {
        if (!plugin.isEnabled()) return;
        mappings.findAll().thenCompose(all -> Sync.main(plugin, () -> {
            for (WorldGuardRegionMapping mapping : all) {
                World world = Bukkit.getWorld(mapping.worldName());
                if (world == null) {
                    plugin.getLogger().warning("WorldGuard mapping " + mapping.landId()
                            + " is unavailable or orphaned because world " + mapping.worldName() + " is not loaded.");
                } else {
                    reportMapping(world, mapping);
                }
            }
        })).exceptionally(error -> {
            if (plugin.isEnabled()) {
                plugin.getLogger().warning("WorldGuard region reconcile failed: " + error.getMessage());
            }
            return null;
        });
    }

    private void reportMapping(World world, WorldGuardRegionMapping mapping) {
        if (mapping.state() == WorldGuardRegionMapping.State.PENDING) {
            plugin.getLogger().warning("WorldGuard mapping " + mapping.landId()
                    + " is pending and requires manual reconciliation.");
        } else if (!adapter.exists(world, mapping.regionId())) {
            plugin.getLogger().warning("Mapped WorldGuard region " + mapping.regionId()
                    + " for land " + mapping.landId() + " was deleted externally.");
        } else if (mapping.expectedFingerprint().isBlank()
                || !mapping.expectedFingerprint().equals(adapter.fingerprint(world, mapping.regionId()))) {
            plugin.getLogger().warning("Mapped WorldGuard region " + mapping.regionId()
                    + " for land " + mapping.landId() + " was modified externally.");
        }
    }

    private CompletableFuture<WorldGuardRegionMapping> reserveOrReuse(
            World world, String landId, Optional<WorldGuardRegionMapping> existing,
            String expectedFingerprint) {
        if (existing.isPresent()) {
            WorldGuardRegionMapping mapping = existing.get();
            if (!mapping.worldName().equals(world.getName())) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Land mapping belongs to another world"));
            }
            return CompletableFuture.completedFuture(mapping);
        }
        return reserveCandidate(world, landId, expectedFingerprint,
                RegionIdCandidates.forLand(landId), 0);
    }

    private CompletableFuture<WorldGuardRegionMapping> reserveCandidate(
            World world, String landId, String expectedFingerprint, List<String> candidates, int index) {
        if (index >= candidates.size()) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("No available WorldGuard region ID for land " + landId));
        }
        String candidate = candidates.get(index);
        return Sync.main(plugin, () -> adapter.exists(world, candidate)).thenCompose(regionExists -> {
            if (regionExists) {
                return reserveCandidate(world, landId, expectedFingerprint, candidates, index + 1);
            }
            return mappings.findByRegionId(candidate).thenCompose(reserved -> reserved.isPresent()
                    ? reserveCandidate(world, landId, expectedFingerprint, candidates, index + 1)
                    : mappings.reserve(landId, world.getName(), candidate, expectedFingerprint));
        });
    }

    private WorldGuardRegionAdapter.Definition withRegionId(
            WorldGuardRegionAdapter.Definition definition, String regionId) {
        return new WorldGuardRegionAdapter.Definition(regionId, definition.shape(), definition.minX(),
                definition.maxX(), definition.minY(), definition.maxY(), definition.minZ(), definition.maxZ(),
                definition.points(), definition.owner(), definition.members(), definition.flags());
    }
}
