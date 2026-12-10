package vn.valoria.land.api.model;

import java.util.Locale;
import java.util.Objects;

public record BlockKey(String namespace, String id, BlockKeyKind kind) {
    public BlockKey {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        namespace = namespace.trim().toLowerCase(Locale.ROOT);
        id = id.trim().toLowerCase(Locale.ROOT);
        if (namespace.isEmpty() || id.isEmpty()) {
            throw new IllegalArgumentException("BlockKey namespace and id must not be blank");
        }
    }

    public static BlockKey vanilla(String materialName) {
        String normalized = materialName.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("minecraft:")) {
            normalized = normalized.substring("minecraft:".length());
        }
        return new BlockKey("minecraft", normalized, BlockKeyKind.VANILLA);
    }

    public static BlockKey parse(String raw, BlockKeyKind defaultKind) {
        Objects.requireNonNull(raw, "raw");
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("furniture:")) {
            String rest = normalized.substring("furniture:".length());
            int colon = rest.indexOf(':');
            if (colon <= 0 || colon == rest.length() - 1) {
                throw new IllegalArgumentException("Invalid furniture BlockKey: " + raw);
            }
            return new BlockKey(rest.substring(0, colon), rest.substring(colon + 1), BlockKeyKind.FURNITURE);
        }
        if (normalized.startsWith("item:")) {
            String rest = normalized.substring("item:".length());
            int colon = rest.indexOf(':');
            if (colon <= 0 || colon == rest.length() - 1) {
                throw new IllegalArgumentException("Invalid item BlockKey: " + raw);
            }
            return new BlockKey(rest.substring(0, colon), rest.substring(colon + 1), BlockKeyKind.CUSTOM_ITEM);
        }
        int colon = normalized.indexOf(':');
        if (colon < 0) {
            return new BlockKey("minecraft", normalized, defaultKind);
        }
        String ns = normalized.substring(0, colon);
        String id = normalized.substring(colon + 1);
        return new BlockKey(ns, id, "minecraft".equals(ns) ? BlockKeyKind.VANILLA : defaultKind);
    }

    public String canonicalName() {
        return namespace + ":" + id;
    }

    @Override
    public String toString() {
        return switch (kind) {
            case FURNITURE -> "furniture:" + namespace + ":" + id;
            case CUSTOM_ITEM -> "item:" + namespace + ":" + id;
            default -> namespace + ":" + id;
        };
    }
}
