package vn.valoria.land.rules;

import vn.valoria.land.api.CustomContentAPI;
import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockPosition;
import vn.valoria.land.api.model.ItemSnapshot;
import vn.valoria.land.api.spi.CustomContentProvider;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages optional CustomContentProvider implementations (ItemsAdder, Oraxen, third-party) and syncs known keys.
 */
public final class ProviderRegistry implements CustomContentAPI {
    public enum LifecycleState { PENDING, READY, INACTIVE }

    private final BlockKeyRegistry keyRegistry;
    private final Map<String, CustomContentProvider> providers = new ConcurrentHashMap<>();
    private final List<Runnable> reloadListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public ProviderRegistry(BlockKeyRegistry keyRegistry) {
        this.keyRegistry = keyRegistry;
    }

    @Override
    public void registerProvider(CustomContentProvider provider) {
        String id = provider.providerId().toLowerCase(Locale.ROOT);
        providers.put(id, provider);
        syncProviderKeys(provider);
        notifyReload();
    }

    @Override
    public void unregisterProvider(String providerId) {
        if (providerId == null) return;
        providers.remove(providerId.toLowerCase(Locale.ROOT));
        notifyReload();
    }

    @Override
    public Optional<CustomContentProvider> getProvider(String providerId) {
        if (providerId == null) return Optional.empty();
        return Optional.ofNullable(providers.get(providerId.toLowerCase(Locale.ROOT)));
    }

    @Override
    public Collection<CustomContentProvider> getProviders() {
        return List.copyOf(providers.values());
    }

    @Override
    public Optional<BlockKey> findBlockKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) return Optional.empty();
        try {
            BlockKey parsed = BlockKey.parse(rawKey, vn.valoria.land.api.model.BlockKeyKind.CUSTOM_BLOCK);
            if ("minecraft".equals(parsed.namespace())) {
                return Optional.of(parsed);
            }
            for (CustomContentProvider p : providers.values()) {
                if (p.exists(parsed)) return Optional.of(parsed);
            }
            return Optional.empty();
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    public LifecycleState stateOf(String providerId) {
        CustomContentProvider provider = providers.get(providerId.toLowerCase(Locale.ROOT));
        if (provider == null) return LifecycleState.INACTIVE;
        return provider.isReady() ? LifecycleState.READY : LifecycleState.PENDING;
    }

    public boolean anyPending() {
        return providers.values().stream().anyMatch(p -> !p.isReady());
    }

    public void syncAllKeys() {
        providers.values().forEach(this::syncProviderKeys);
        notifyReload();
    }

    public Optional<BlockKey> resolveBlock(BlockPosition position) {
        for (CustomContentProvider provider : providers.values()) {
            if (!provider.isReady()) continue;
            Optional<BlockKey> resolved = provider.resolveBlock(position);
            if (resolved.isPresent()) {
                keyRegistry.register(resolved.get());
                return resolved;
            }
        }
        return Optional.empty();
    }

    public Optional<BlockKey> resolveEntity(UUID entityId) {
        for (CustomContentProvider provider : providers.values()) {
            if (!provider.isReady()) continue;
            Optional<BlockKey> resolved = provider.resolveEntity(entityId);
            if (resolved.isPresent()) {
                keyRegistry.register(resolved.get());
                return resolved;
            }
        }
        return Optional.empty();
    }

    public Optional<BlockKey> resolveItem(ItemSnapshot item) {
        for (CustomContentProvider provider : providers.values()) {
            if (!provider.isReady()) continue;
            Optional<BlockKey> resolved = provider.resolveItem(item);
            if (resolved.isPresent()) {
                keyRegistry.register(resolved.get());
                return resolved;
            }
        }
        return Optional.empty();
    }

    public void onReload(Runnable listener) {
        reloadListeners.add(listener);
    }

    private void syncProviderKeys(CustomContentProvider provider) {
        if (!provider.isReady()) return;
        Set<BlockKey> keys = provider.listAllKnown();
        if (keys != null) {
            keys.forEach(keyRegistry::register);
        }
    }

    private void notifyReload() {
        reloadListeners.forEach(Runnable::run);
    }
}
