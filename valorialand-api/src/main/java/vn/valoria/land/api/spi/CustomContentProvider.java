package vn.valoria.land.api.spi;

import vn.valoria.land.api.model.BlockKey;
import vn.valoria.land.api.model.BlockPosition;
import vn.valoria.land.api.model.ItemSnapshot;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Service Provider Interface for custom content plugins (ItemsAdder, Oraxen, etc.).
 */
public interface CustomContentProvider {
    String providerId();

    boolean isReady();

    Optional<BlockKey> resolveBlock(BlockPosition pos);

    Optional<BlockKey> resolveEntity(UUID entityId);

    Optional<BlockKey> resolveItem(ItemSnapshot item);

    Set<BlockKey> listAllKnown();

    boolean exists(BlockKey key);
}
