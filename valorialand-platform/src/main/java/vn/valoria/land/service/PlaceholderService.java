package vn.valoria.land.service;

import vn.valoria.land.api.model.Land;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.integration.PlaceholderExpansion;

import java.util.Collection;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * In-memory cached PlaceholderAPI resolver (spec section 35) — zero DB queries on TAB/scoreboard refresh.
 */
public final class PlaceholderService implements PlaceholderExpansion.DataSource {
    private final ValoriaLandApiImpl api;

    public PlaceholderService(ValoriaLandApiImpl api) {
        this.api = api;
    }

    @Override
    public String resolve(UUID playerId, String worldName, Integer x, Integer y, Integer z, String params) {
        if (params == null || params.isBlank()) return null;
        String key = params.toLowerCase(Locale.ROOT);

        // Server-wide stats from cached snapshot
        if (key.startsWith("server_")) {
            Collection<Land> all = api.cachedLands();
            return switch (key) {
                case "server_total" -> Integer.toString(all.size());
                case "server_available" -> Long.toString(all.stream().filter(l -> l.status() == LandStatus.AVAILABLE).count());
                case "server_rented" -> Long.toString(all.stream().filter(l -> l.status() == LandStatus.RENTED).count());
                case "server_owned" -> Long.toString(all.stream().filter(l -> l.status() == LandStatus.OWNED).count());
                case "server_expired" -> Long.toString(all.stream().filter(l -> l.status() == LandStatus.EXPIRED_LOCKED).count());
                default -> null;
            };
        }

        // Player stats
        if (playerId != null && key.startsWith("player_")) {
            Collection<Land> all = api.cachedLands();
            long rented = 0;
            long owned = 0;
            for (Land l : all) {
                Optional<UUID> holder = api.getCachedHolder(l.id());
                if (holder.isPresent() && holder.get().equals(playerId)) {
                    if (l.status() == LandStatus.RENTED) rented++;
                    else if (l.status() == LandStatus.OWNED) owned++;
                }
            }
            return switch (key) {
                case "player_total" -> Long.toString(rented + owned);
                case "player_rented" -> Long.toString(rented);
                case "player_owned" -> Long.toString(owned);
                case "player_memberships" -> "0";
                case "player_next_expiry" -> "-";
                default -> null;
            };
        }

        // Current-location land lookup via SpatialIndex
        Land currentLand = null;
        if (worldName != null && x != null && y != null && z != null) {
            Optional<String> landId = api.spatialIndex().findAt(worldName, x, y, z);
            if (landId.isPresent()) currentLand = api.getCachedLand(landId.get()).orElse(null);
        }

        if (key.equals("sale_price")) {
            return currentLand == null ? "-" : api.formatAmount(currentLand.salePrice());
        }
        if (key.startsWith("rental_")) {
            if (currentLand == null) return "-";
            return switch (key) {
                case "rental_price" -> api.formatAmount(currentLand.rentalPrice());
                case "rental_status" -> currentLand.status().name();
                case "rental_expires", "rental_remaining" -> "-";
                default -> null;
            };
        }
        if (key.startsWith("land_")) {
            String field = key.substring("land_".length());
            Land target = currentLand;
            // Support land_<id>_<field>
            int sep = field.lastIndexOf('_');
            if (sep > 0) {
                String maybeId = field.substring(0, sep);
                Optional<Land> byId = api.getCachedLand(maybeId);
                if (byId.isPresent()) {
                    target = byId.get();
                    field = field.substring(sep + 1);
                }
            }
            if (target == null) return "-";
            Land finalTarget = target;
            return switch (field) {
                case "id" -> finalTarget.id();
                case "name" -> finalTarget.name();
                case "type" -> finalTarget.type();
                case "status" -> finalTarget.status().name();
                case "area" -> Long.toString(finalTarget.area());
                case "world" -> String.valueOf(finalTarget.worldName());
                case "owner" -> finalTarget.status() == LandStatus.OWNED
                        ? api.getCachedHolder(finalTarget.id()).map(UUID::toString).orElse("-") : "-";
                case "tenant" -> finalTarget.status() == LandStatus.RENTED
                        ? api.getCachedHolder(finalTarget.id()).map(UUID::toString).orElse("-") : "-";
                default -> null;
            };
        }

        return null;
    }
}
