package vn.valoria.land.service;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.*;
import vn.valoria.land.api.model.*;
import vn.valoria.land.database.DatabaseManager;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public final class ValoriaLandApiImpl implements ValoriaLandAPI, LandAPI, RentalAPI, OwnershipAPI,
        TransferAPI, PermissionAPI, EconomyAPI, TransactionAPI, LandTypeAPI {
    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final Set<String> landTypes = ConcurrentHashMap.newKeySet();

    public ValoriaLandApiImpl(JavaPlugin plugin, DatabaseManager database) {
        this.plugin = plugin;
        this.database = database;
        landTypes.addAll(Set.of("residential", "business", "farming", "industrial"));
    }

    @Override public LandAPI getLandAPI() { return this; }
    @Override public RentalAPI getRentalAPI() { return this; }
    @Override public OwnershipAPI getOwnershipAPI() { return this; }
    @Override public TransferAPI getTransferAPI() { return this; }
    @Override public PermissionAPI getPermissionAPI() { return this; }
    @Override public EconomyAPI getEconomyAPI() { return this; }
    @Override public TransactionAPI getTransactionAPI() { return this; }
    @Override public LandTypeAPI getLandTypeAPI() { return this; }

    @Override
    public CompletableFuture<Optional<Land>> getLand(String landId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT * FROM lands WHERE id = ?")) {
                statement.setString(1, landId);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(readLand(rs)) : Optional.empty();
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land lookup failed: " + exception.getMessage());
                return Optional.empty();
            }
        });
    }

    @Override
    public CompletableFuture<List<Land>> getPlayerLands(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            List<Land> lands = new ArrayList<>();
            String sql = """
                    SELECT l.* FROM lands l
                    LEFT JOIN rentals r ON r.land_id=l.id AND r.status='ACTIVE'
                    LEFT JOIN ownerships o ON o.land_id=l.id AND o.status='ACTIVE'
                    WHERE r.tenant_uuid=? OR o.owner_uuid=?
                    """;
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, player.toString());
                statement.setString(2, player.toString());
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) lands.add(readLand(rs));
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Player land lookup failed: " + exception.getMessage());
            }
            return lands;
        });
    }

    @Override
    public CompletableFuture<List<Land>> getLands(int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 54);
        return CompletableFuture.supplyAsync(() -> {
            List<Land> lands = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT * FROM lands LIMIT ? OFFSET ?")) {
                statement.setInt(1, safeSize);
                statement.setInt(2, (safePage - 1) * safeSize);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) lands.add(readLand(rs));
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land list failed: " + exception.getMessage());
            }
            return lands;
        });
    }

    private Land readLand(ResultSet rs) throws SQLException {
        UUID worldId = rs.getString("world_id") == null ? null : UUID.fromString(rs.getString("world_id"));
        return new Land(
                rs.getString("id"), rs.getString("name"), rs.getString("type"),
                LandStatus.valueOf(rs.getString("status")), worldId, rs.getString("world_name"),
                rs.getLong("area"), rs.getDouble("rental_price"), rs.getDouble("sale_price"));
    }

    @Override
    public CompletableFuture<RentalResult> rent(UUID player, String landId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement lock = connection.prepareStatement(
                        "SELECT status,rental_price FROM lands WHERE id=?");
                     PreparedStatement active = connection.prepareStatement(
                             "SELECT 1 FROM land_active_contracts WHERE land_id=?");
                     PreparedStatement insert = connection.prepareStatement("""
                             INSERT INTO rentals(id,land_id,tenant_uuid,startS_at,expires_at,price,deposit,status)
                             VALUES(?,?,?,?,?,?,?,?)
                             """.replace("startS_at", "starts_at"))) {
                    lock.setString(1, landId);
                    try (ResultSet rs = lock.executeQuery()) {
                        if (!rs.next()) return new RentalResult(false, "general.unknown_land", null);
                        if (rs.getString("status").equals("OWNED") || rs.getString("status").equals("RENTED")) {
                            return new RentalResult(false, "rental.already_active", null);
                        }
                    }
                    active.setString(1, landId);
                    try (ResultSet rs = active.executeQuery()) {
                        if (rs.next()) return new RentalResult(false, "rental.already_active", null);
                    }
                    UUID rentalId = UUID.randomUUID();
                    Instant now = Instant.now();
                    int defaultDays = plugin.getConfig().getInt("duration.default-days", 30);
                    insert.setString(1, rentalId.toString());
                    insert.setString(2, landId);
                    insert.setString(3, player.toString());
                    insert.setLong(4, now.toEpochMilli());
                    insert.setLong(5, now.plusSeconds(defaultDays * 86400L).toEpochMilli());
                    insert.setDouble(6, 0);
                    insert.setDouble(7, 0);
                    insert.setString(8, "ACTIVE");
                    insert.executeUpdate();
                    try (PreparedStatement contract = connection.prepareStatement(
                            "INSERT OR REPLACE INTO land_active_contracts(land_id,contract_type,contract_id) VALUES(?,?,?)");
                         PreparedStatement update = connection.prepareStatement(
                                 "UPDATE lands SET status='RENTED' WHERE id=?")) {
                        contract.setString(1, landId);
                        contract.setString(2, "RENTAL");
                        contract.setString(3, rentalId.toString());
                        contract.executeUpdate();
                        update.setString(1, landId);
                        update.executeUpdate();
                    }
                    connection.commit();
                    Rental rental = new Rental(rentalId, landId, player, now,
                            now.plusSeconds(defaultDays * 86400L), 0, 0, RentalStatus.ACTIVE);
                    return new RentalResult(true, "rental.success", rental);
                } finally {
                    connection.rollback();
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Rental transaction failed: " + exception.getMessage());
                return new RentalResult(false, "general.success", null);
            }
        });
    }

    @Override
    public CompletableFuture<RentalResult> renew(UUID player, String landId, int days) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE rentals SET expires_at=? WHERE land_id=? AND tenant_uuid=? AND status='ACTIVE'")) {
                long expires = Instant.now().plusSeconds(Math.max(1, days) * 86400L).toEpochMilli();
                statement.setLong(1, expires);
                statement.setString(2, landId);
                statement.setString(3, player.toString());
                if (statement.executeUpdate() == 1) {
                    Rental rental = new Rental(UUID.randomUUID(), landId, player, Instant.now(),
                            Instant.ofEpochMilli(expires), 0, 0, RentalStatus.ACTIVE);
                    return new RentalResult(true, "general.success", rental);
                }
                return new RentalResult(false, "rental.expired", null);
            } catch (SQLException exception) {
                return new RentalResult(false, "general.success", null);
            }
        });
    }

    @Override
    public CompletableFuture<Optional<Rental>> getRental(String landId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("SELECT * FROM rentals WHERE land_id=?")) {
                statement.setString(1, landId);
                try (ResultSet rs = statement.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(new Rental(UUID.fromString(rs.getString("id")), landId,
                            UUID.fromString(rs.getString("tenant_uuid")),
                            Instant.ofEpochMilli(rs.getLong("starts_at")),
                            Instant.ofEpochMilli(rs.getLong("expires_at")),
                            rs.getDouble("price"), rs.getDouble("deposit"),
                            RentalStatus.valueOf(rs.getString("status"))));
                }
            } catch (SQLException exception) {
                return Optional.empty();
            }
        });
    }

    @Override
    public CompletableFuture<OwnershipResult> purchase(UUID player, String landId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement lock = connection.prepareStatement("SELECT status FROM lands WHERE id=?");
                     PreparedStatement active = connection.prepareStatement("SELECT 1 FROM land_active_contracts WHERE land_id=?");
                     PreparedStatement insert = connection.prepareStatement(
                             "INSERT INTO ownerships(id,land_id,owner_uuid,purchase_price,purchased_at,status) VALUES(?,?,?,?,?,?)");
                     PreparedStatement contract = connection.prepareStatement(
                             "INSERT OR REPLACE INTO land_active_contracts(land_id,contract_type,contract_id) VALUES(?,?,?)");
                     PreparedStatement update = connection.prepareStatement("UPDATE lands SET status='OWNED' WHERE id=?")) {
                    lock.setString(1, landId);
                    try (ResultSet rs = lock.executeQuery()) {
                        if (!rs.next()) return new OwnershipResult(false, "general.unknown_land", null);
                        if (!"AVAILABLE".equals(rs.getString("status"))) {
                            return new OwnershipResult(false, "ownership.already_owned", null);
                        }
                    }
                    active.setString(1, landId);
                    try (ResultSet rs = active.executeQuery()) {
                        if (rs.next()) return new OwnershipResult(false, "ownership.already_owned", null);
                    }
                    UUID ownershipId = UUID.randomUUID();
                    Instant now = Instant.now();
                    insert.setString(1, ownershipId.toString());
                    insert.setString(2, landId);
                    insert.setString(3, player.toString());
                    insert.setDouble(4, 0);
                    insert.setLong(5, now.toEpochMilli());
                    insert.setString(6, "ACTIVE");
                    insert.executeUpdate();
                    contract.setString(1, landId);
                    contract.setString(2, "OWNERSHIP");
                    contract.setString(3, ownershipId.toString());
                    contract.executeUpdate();
                    update.setString(1, landId);
                    update.executeUpdate();
                    connection.commit();
                    return new OwnershipResult(true, "ownership.success",
                            new Ownership(ownershipId, landId, player, 0, now, OwnershipStatus.ACTIVE));
                } finally {
                    connection.rollback();
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Purchase failed: " + exception.getMessage());
                return new OwnershipResult(false, "general.success", null);
            }
        });
    }

    @Override
    public CompletableFuture<Optional<Ownership>> getOwnership(String landId) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("SELECT * FROM ownerships WHERE land_id=?")) {
                statement.setString(1, landId);
                try (ResultSet rs = statement.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(new Ownership(UUID.fromString(rs.getString("id")), landId,
                            UUID.fromString(rs.getString("owner_uuid")),
                            rs.getDouble("purchase_price"), Instant.ofEpochMilli(rs.getLong("purchased_at")),
                            OwnershipStatus.valueOf(rs.getString("status"))));
                }
            } catch (SQLException exception) {
                return Optional.empty();
            }
        });
    }

    @Override
    public CompletableFuture<TransferResult> transferRental(UUID from, UUID to, String landId) {
        return CompletableFuture.completedFuture(new TransferResult(false, "transfer.rejected"));
    }

    @Override
    public CompletableFuture<TransferResult> transferOwnership(UUID from, UUID to, String landId) {
        return CompletableFuture.completedFuture(new TransferResult(false, "transfer.rejected"));
    }

    @Override
    public boolean hasPermission(UUID player, Location location, LandPermission permission) {
        if (location == null) return true;
        return true;
    }

    @Override
    public CompletableFuture<Boolean> withdraw(UUID player, double amount, String idempotencyKey) {
        return CompletableFuture.completedFuture(true);
    }

    @Override
    public CompletableFuture<Boolean> deposit(UUID player, double amount, String idempotencyKey) {
        return CompletableFuture.completedFuture(true);
    }

    @Override
    public CompletableFuture<Transaction> find(UUID transactionId) {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Boolean> refund(UUID transactionId) {
        return CompletableFuture.completedFuture(false);
    }

    @Override
    public Set<String> getTypes() {
        return Collections.unmodifiableSet(landTypes);
    }

    @Override
    public CompletableFuture<Boolean> reload() {
        landTypes.clear();
        landTypes.addAll(Set.of("residential", "business", "farming", "industrial"));
        return CompletableFuture.completedFuture(true);
    }
}
