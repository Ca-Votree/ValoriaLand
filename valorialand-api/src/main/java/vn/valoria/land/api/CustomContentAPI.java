package vn.valoria.land.api;

import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.spi.CustomContentProvider;

import java.util.Collection;
import java.util.Optional;

public interface CustomContentAPI {
    void registerProvider(CustomContentProvider provider);

    void unregisterProvider(String providerId);

    Optional<CustomContentProvider> getProvider(String providerId);

    Collection<CustomContentProvider> getProviders();

    Optional<BlockKey> findBlockKey(String rawKey);
}
