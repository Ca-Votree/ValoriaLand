package vn.valoria.land.geometry;

import vn.valoria.land.api.model.BoundingBox2D;
import vn.valoria.land.api.model.LandGeometry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * In-memory chunk-grid spatial index for O(1) block-to-land lookup and fast overlap screening.
 */
public final class SpatialIndex {
    public record Entry(String landId, LandGeometry geometry) {}

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, Entry> byId = new HashMap<>();
    private final Map<String, Map<Long, List<Entry>>> byWorldChunk = new HashMap<>();

    public void put(String landId, LandGeometry geometry) {
        String id = landId.toLowerCase(Locale.ROOT);
        lock.writeLock().lock();
        try {
            removeInternal(id);
            Entry entry = new Entry(id, geometry);
            byId.put(id, entry);
            Map<Long, List<Entry>> chunks = byWorldChunk.computeIfAbsent(geometry.getWorldName(), ignored -> new HashMap<>());
            BoundingBox2D box = geometry.getBounds();
            int minCx = Math.floorDiv(box.minX(), 16);
            int maxCx = Math.floorDiv(box.maxX(), 16);
            int minCz = Math.floorDiv(box.minZ(), 16);
            int maxCz = Math.floorDiv(box.maxZ(), 16);
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    chunks.computeIfAbsent(chunkKey(cx, cz), ignored -> new ArrayList<>(2)).add(entry);
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void remove(String landId) {
        if (landId == null) return;
        lock.writeLock().lock();
        try {
            removeInternal(landId.toLowerCase(Locale.ROOT));
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void replaceAll(Map<String, LandGeometry> all) {
        lock.writeLock().lock();
        try {
            byId.clear();
            byWorldChunk.clear();
            for (Map.Entry<String, LandGeometry> e : all.entrySet()) {
                putInternal(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void clear() {
        lock.writeLock().lock();
        try {
            byId.clear();
            byWorldChunk.clear();
        } finally {
            lock.writeLock().unlock();
        }
    }

    public Optional<String> findAt(String worldName, int x, int y, int z) {
        if (worldName == null) return Optional.empty();
        lock.readLock().lock();
        try {
            Map<Long, List<Entry>> chunks = byWorldChunk.get(worldName);
            if (chunks == null) return Optional.empty();
            List<Entry> bucket = chunks.get(chunkKey(Math.floorDiv(x, 16), Math.floorDiv(z, 16)));
            if (bucket == null) return Optional.empty();
            for (Entry entry : bucket) {
                if (entry.geometry().contains(x, y, z)) {
                    return Optional.of(entry.landId());
                }
            }
            return Optional.empty();
        } finally {
            lock.readLock().unlock();
        }
    }

    public Optional<LandGeometry> getGeometry(String landId) {
        if (landId == null) return Optional.empty();
        lock.readLock().lock();
        try {
            Entry entry = byId.get(landId.toLowerCase(Locale.ROOT));
            return entry == null ? Optional.empty() : Optional.of(entry.geometry());
        } finally {
            lock.readLock().unlock();
        }
    }

    public List<String> findOverlapping(LandGeometry candidate, String excludeLandId) {
        if (candidate == null) return List.of();
        String excluded = excludeLandId == null ? null : excludeLandId.toLowerCase(Locale.ROOT);
        lock.readLock().lock();
        try {
            Map<Long, List<Entry>> chunks = byWorldChunk.get(candidate.getWorldName());
            if (chunks == null) return List.of();
            BoundingBox2D box = candidate.getBounds();
            int minCx = Math.floorDiv(box.minX(), 16);
            int maxCx = Math.floorDiv(box.maxX(), 16);
            int minCz = Math.floorDiv(box.minZ(), 16);
            int maxCz = Math.floorDiv(box.maxZ(), 16);
            Set<String> seen = new HashSet<>();
            List<String> overlaps = new ArrayList<>();
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    List<Entry> bucket = chunks.get(chunkKey(cx, cz));
                    if (bucket == null) continue;
                    for (Entry entry : bucket) {
                        if (entry.landId().equals(excluded) || !seen.add(entry.landId())) continue;
                        if (candidate.intersects(entry.geometry())) {
                            overlaps.add(entry.landId());
                        }
                    }
                }
            }
            return Collections.unmodifiableList(overlaps);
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

    private void putInternal(String id, LandGeometry geometry) {
        Entry entry = new Entry(id, geometry);
        byId.put(id, entry);
        Map<Long, List<Entry>> chunks = byWorldChunk.computeIfAbsent(geometry.getWorldName(), ignored -> new HashMap<>());
        BoundingBox2D box = geometry.getBounds();
        int minCx = Math.floorDiv(box.minX(), 16);
        int maxCx = Math.floorDiv(box.maxX(), 16);
        int minCz = Math.floorDiv(box.minZ(), 16);
        int maxCz = Math.floorDiv(box.maxZ(), 16);
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                chunks.computeIfAbsent(chunkKey(cx, cz), ignored -> new ArrayList<>(2)).add(entry);
            }
        }
    }

    private void removeInternal(String id) {
        Entry old = byId.remove(id);
        if (old == null) return;
        Map<Long, List<Entry>> chunks = byWorldChunk.get(old.geometry().getWorldName());
        if (chunks == null) return;
        BoundingBox2D box = old.geometry().getBounds();
        int minCx = Math.floorDiv(box.minX(), 16);
        int maxCx = Math.floorDiv(box.maxX(), 16);
        int minCz = Math.floorDiv(box.minZ(), 16);
        int maxCz = Math.floorDiv(box.maxZ(), 16);
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                long key = chunkKey(cx, cz);
                List<Entry> bucket = chunks.get(key);
                if (bucket != null) {
                    bucket.removeIf(e -> e.landId().equals(id));
                    if (bucket.isEmpty()) chunks.remove(key);
                }
            }
        }
    }

    private static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xffffffffL);
    }
}
