package vn.valoria.land.service;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.*;
import vn.valoria.land.api.model.*;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.pricing.PricingService;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

public final class ValoriaLandApiImpl implements ValoriaLandAPI, LandAPI, RentalAPI, OwnershipAPI,
        TransferAPI, PermissionAPI, EconomyAPI, TransactionAPI, LandTypeAPI {
    public record LandMember(UUID playerId, String role) {}
    public record LandActionResult(boolean success, String messageKey) {}
    public record LandMembersResult(boolean authorized, List<LandMember> members) {
        public LandMembersResult {
            members = List.copyOf(members);
        }
    }

    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final ConfigManager configManager;
    private final EconomyService economy;
    private final Set<String> landTypes = ConcurrentHashMap.newKeySet();
    private volatile PricingService pricing;

    public ValoriaLandApiImpl(JavaPlugin plugin, DatabaseManager database,
                              ConfigManager configManager, EconomyService economy) {
        this.plugin = plugin;
        this.database = database;
        this.configManager = configManager;
        this.economy = economy;
        reloadPricing();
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
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         """
                         SELECT l.*,p.rental_price_minor,p.sale_price_minor
                         FROM lands l LEFT JOIN land_pricing p ON p.land_id=l.id
                         WHERE LOWER(l.id)=?
                         """)) {
                statement.setString(1, landId);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(readLand(rs)) : Optional.empty();
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land lookup failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    @Override
    public CompletableFuture<List<Land>> getPlayerLands(UUID player) {
        return database.supplyAsync(() -> {
            List<Land> lands = new ArrayList<>();
            String sql = """
                    SELECT l.*,p.rental_price_minor,p.sale_price_minor FROM lands l
                    LEFT JOIN land_pricing p ON p.land_id=l.id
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
                throw new CompletionException(exception);
            }
            return lands;
        });
    }

    @Override
    public CompletableFuture<List<Land>> getLands(int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 54);
        return database.supplyAsync(() -> {
            List<Land> lands = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         """
                         SELECT l.*,p.rental_price_minor,p.sale_price_minor
                         FROM lands l LEFT JOIN land_pricing p ON p.land_id=l.id
                         ORDER BY l.id LIMIT ? OFFSET ?
                         """)) {
                statement.setInt(1, safeSize);
                statement.setInt(2, (safePage - 1) * safeSize);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) lands.add(readLand(rs));
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land list failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
            return lands;
        });
    }

    private Land readLand(ResultSet rs) throws SQLException {
        UUID worldId = rs.getString("world_id") == null ? null : UUID.fromString(rs.getString("world_id"));
        long rentalMinor = rs.getLong("rental_price_minor");
        Money rentalOverride = rs.wasNull() ? null : Money.ofMinorUnits(rentalMinor);
        long saleMinor = rs.getLong("sale_price_minor");
        Money saleOverride = rs.wasNull() ? null : Money.ofMinorUnits(saleMinor);
        PricingService.Price effectivePrice = resolvePrice(
                rs.getString("id"), rentalOverride, saleOverride, rs.getString("type"));
        return new Land(
                rs.getString("id"), configManager.landName(
                        rs.getString("id"), rs.getString("name")), rs.getString("type"),
                LandStatus.valueOf(rs.getString("status")), worldId, rs.getString("world_name"),
                rs.getLong("area"), new LandPricing(effectivePrice.rental(), effectivePrice.sale()));
    }

    public void reloadEconomy() {
        economy.reload();
    }

    public void reloadPricing() {
        pricing = new PricingService(configManager.globalRentalPrice(), configManager.globalSalePrice());
    }

    private PricingService.Price resolvePrice(
            String landId, Money rentalOverride, Money saleOverride, String landType) {
        return pricing.resolve(landId, rentalOverride, saleOverride,
                configManager.typeRentalPrice(landType), configManager.typeSalePrice(landType));
    }

    public String formatAmount(double amount) {
        return economy.format(amount);
    }

    @Override
    public CompletableFuture<RentalResult> rent(UUID player, String landId) {
        return createRentalContract(player, landId).thenCompose(result -> {
            if (!result.success() || result.rental() == null) {
                return CompletableFuture.completedFuture(result);
            }
            Rental rental = result.rental();
            return withdraw(player, rental.price(), "rent:" + rental.id())
                    .handle((paid, error) -> error == null && paid).thenCompose(paid -> {
                if (paid) return CompletableFuture.completedFuture(result);
                return cancelUnpaidRental(rental).thenApply(ignored -> new RentalResult(false,
                        economy.isAvailable() ? "economy.insufficient_balance" : "economy.unavailable", null));
            });
        });
    }

    private CompletableFuture<RentalResult> createRentalContract(UUID player, String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    double price;
                    double deposit;
                    int defaultDays;
                    try (PreparedStatement lock = connection.prepareStatement(
                            """
                            SELECT l.status,l.type,p.rental_price_minor,
                                l.rental_duration_days,l.rental_deposit
                            FROM lands l LEFT JOIN land_pricing p ON p.land_id=l.id
                            WHERE LOWER(l.id)=?
                            """)) {
                        lock.setString(1, landId);
                        try (ResultSet rs = lock.executeQuery()) {
                            if (!rs.next()) return new RentalResult(false, "general.unknown_land", null);
                            if (!"AVAILABLE".equals(rs.getString("status"))) {
                                return new RentalResult(false, "rental.already_active", null);
                            }
                            long overrideMinor = rs.getLong("rental_price_minor");
                            Money rentalOverride = rs.wasNull() ? null : Money.ofMinorUnits(overrideMinor);
                            price = resolvePrice(landId, rentalOverride, null, rs.getString("type"))
                                    .rental().toBigDecimal(2).doubleValue();
                            defaultDays = Math.max(1, rs.getInt("rental_duration_days"));
                            deposit = rs.getDouble("rental_deposit");
                        }
                    }
                    try (PreparedStatement active = connection.prepareStatement(
                            "SELECT 1 FROM land_active_contracts WHERE land_id=?")) {
                        active.setString(1, landId);
                        try (ResultSet rs = active.executeQuery()) {
                            if (rs.next()) return new RentalResult(false, "rental.already_active", null);
                        }
                    }

                    UUID rentalId = UUID.randomUUID();
                    Instant now = Instant.now();
                    long expiresAt = now.plusSeconds(defaultDays * 86400L).toEpochMilli();
                    int reused;
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE rentals
                            SET id=?,tenant_uuid=?,starts_at=?,expires_at=?,price=?,deposit=?,status='ACTIVE'
                            WHERE land_id=? AND status<>'ACTIVE'
                            """)) {
                        update.setString(1, rentalId.toString());
                        update.setString(2, player.toString());
                        update.setLong(3, now.toEpochMilli());
                        update.setLong(4, expiresAt);
                        update.setDouble(5, price);
                        update.setDouble(6, deposit);
                        update.setString(7, landId);
                        reused = update.executeUpdate();
                    }
                    if (reused == 0) {
                        try (PreparedStatement insert = connection.prepareStatement("""
                                INSERT INTO rentals(id,land_id,tenant_uuid,starts_at,expires_at,price,deposit,status)
                                VALUES(?,?,?,?,?,?,?,?)
                                """)) {
                            insert.setString(1, rentalId.toString());
                            insert.setString(2, landId);
                            insert.setString(3, player.toString());
                            insert.setLong(4, now.toEpochMilli());
                            insert.setLong(5, expiresAt);
                            insert.setDouble(6, price);
                            insert.setDouble(7, deposit);
                            insert.setString(8, "ACTIVE");
                            insert.executeUpdate();
                        }
                    }
                    try (PreparedStatement deleteContract = connection.prepareStatement(
                            "DELETE FROM land_active_contracts WHERE land_id=?");
                         PreparedStatement contract = connection.prepareStatement(
                                 "INSERT INTO land_active_contracts(land_id,contract_type,contract_id) VALUES(?,?,?)");
                         PreparedStatement updateLand = connection.prepareStatement(
                                 "UPDATE lands SET status='RENTED' WHERE id=?")) {
                        deleteContract.setString(1, landId);
                        deleteContract.executeUpdate();
                        contract.setString(1, landId);
                        contract.setString(2, "RENTAL");
                        contract.setString(3, rentalId.toString());
                        contract.executeUpdate();
                        updateLand.setString(1, landId);
                        updateLand.executeUpdate();
                    }
                    connection.commit();
                    return new RentalResult(true, "rental.success", new Rental(rentalId, landId, player, now,
                            Instant.ofEpochMilli(expiresAt), price, deposit, RentalStatus.ACTIVE));
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Rental transaction failed: " + exception.getMessage());
                return new RentalResult(false, "general.error", null);
            }
        });
    }

    private CompletableFuture<Void> cancelUnpaidRental(Rental rental) {
        return database.runAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement cancel = connection.prepareStatement(
                             "UPDATE rentals SET status='CANCELLED' WHERE id=? AND status='ACTIVE'");
                     PreparedStatement removeContract = connection.prepareStatement(
                             "DELETE FROM land_active_contracts WHERE land_id=? AND contract_id=?");
                     PreparedStatement releaseLand = connection.prepareStatement(
                             "UPDATE lands SET status='AVAILABLE' WHERE id=? AND status='RENTED'")) {
                    cancel.setString(1, rental.id().toString());
                    if (cancel.executeUpdate() != 1) {
                        connection.rollback();
                        throw new SQLException("Could not cancel unpaid rental " + rental.id());
                    }
                    removeContract.setString(1, rental.landId());
                    removeContract.setString(2, rental.id().toString());
                    removeContract.executeUpdate();
                    releaseLand.setString(1, rental.landId());
                    releaseLand.executeUpdate();
                    connection.commit();
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Could not roll back unpaid rental: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    @Override
    public CompletableFuture<RentalResult> renew(UUID player, String landId, int days) {
        return getRental(landId).thenCompose(optional -> {
            if (optional.isEmpty() || !optional.get().tenant().equals(player)
                    || optional.get().status() != RentalStatus.ACTIVE) {
                return renewContract(player, landId, days);
            }
            Rental rental = optional.get();
            String paymentId = UUID.randomUUID().toString();
            return withdraw(player, rental.price(), "renew:" + paymentId)
                    .handle((paid, error) -> error == null && paid).thenCompose(paid -> {
                if (!paid) {
                    return CompletableFuture.completedFuture(new RentalResult(false,
                            economy.isAvailable() ? "economy.insufficient_balance" : "economy.unavailable", null));
                }
                return renewContract(player, landId, days).thenCompose(result -> {
                    if (result.success()) return CompletableFuture.completedFuture(result);
                    return deposit(player, rental.price(), "renew-refund:" + paymentId)
                            .handle((refunded, error) -> error == null && refunded).thenApply(refunded -> refunded ? result
                                    : new RentalResult(false, "economy.refund_failed", null));
                });
            });
        });
    }

    private CompletableFuture<RentalResult> renewContract(UUID player, String landId, int days) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                String rentalId;
                long startsAt;
                long previousExpiry;
                double price;
                double deposit;
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT id,starts_at,expires_at,price,deposit FROM rentals "
                                + "WHERE land_id=? AND tenant_uuid=? AND status='ACTIVE'")) {
                    select.setString(1, landId);
                    select.setString(2, player.toString());
                    try (ResultSet rs = select.executeQuery()) {
                        if (!rs.next()) return new RentalResult(false, "rental.expired", null);
                        rentalId = rs.getString("id");
                        startsAt = rs.getLong("starts_at");
                        previousExpiry = rs.getLong("expires_at");
                        price = rs.getDouble("price");
                        deposit = rs.getDouble("deposit");
                    }
                }
                long expiresAt = Math.max(Instant.now().toEpochMilli(), previousExpiry)
                        + Math.max(1, days) * 86400_000L;
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE rentals SET expires_at=? WHERE id=? AND status='ACTIVE'")) {
                    update.setLong(1, expiresAt);
                    update.setString(2, rentalId);
                    if (update.executeUpdate() != 1) return new RentalResult(false, "rental.expired", null);
                }
                Rental rental = new Rental(UUID.fromString(rentalId), landId, player,
                        Instant.ofEpochMilli(startsAt), Instant.ofEpochMilli(expiresAt),
                        price, deposit, RentalStatus.ACTIVE);
                return new RentalResult(true, "rental.renewed", rental);
            } catch (SQLException exception) {
                plugin.getLogger().warning("Rental renewal failed: " + exception.getMessage());
                return new RentalResult(false, "general.error", null);
            }
        });
    }

    @Override
    public CompletableFuture<Optional<Rental>> getRental(String landId) {
        return database.supplyAsync(() -> {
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
        return createOwnership(player, landId).thenCompose(result -> {
            if (!result.success() || result.ownership() == null) {
                return CompletableFuture.completedFuture(result);
            }
            Ownership ownership = result.ownership();
            return withdraw(player, ownership.purchasePrice(), "purchase:" + ownership.id())
                    .handle((paid, error) -> error == null && paid).thenCompose(paid -> {
                if (paid) return CompletableFuture.completedFuture(result);
                return cancelUnpaidOwnership(ownership).thenApply(ignored -> new OwnershipResult(false,
                        economy.isAvailable() ? "economy.insufficient_balance" : "economy.unavailable", null));
            });
        });
    }

    private CompletableFuture<OwnershipResult> createOwnership(UUID player, String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    double price;
                    try (PreparedStatement lock = connection.prepareStatement(
                            """
                            SELECT l.status,l.type,p.sale_price_minor
                            FROM lands l LEFT JOIN land_pricing p ON p.land_id=l.id
                            WHERE LOWER(l.id)=?
                            """);
                         PreparedStatement active = connection.prepareStatement(
                                 "SELECT 1 FROM land_active_contracts WHERE land_id=?")) {
                        lock.setString(1, landId);
                        try (ResultSet rs = lock.executeQuery()) {
                            if (!rs.next()) return new OwnershipResult(false, "general.unknown_land", null);
                            if (!"AVAILABLE".equals(rs.getString("status"))) {
                                return new OwnershipResult(false, "ownership.already_owned", null);
                            }
                            long overrideMinor = rs.getLong("sale_price_minor");
                            Money saleOverride = rs.wasNull() ? null : Money.ofMinorUnits(overrideMinor);
                            price = resolvePrice(landId, null, saleOverride, rs.getString("type"))
                                    .sale().toBigDecimal(2).doubleValue();
                        }
                        active.setString(1, landId);
                        try (ResultSet rs = active.executeQuery()) {
                            if (rs.next()) return new OwnershipResult(false, "ownership.already_owned", null);
                        }
                    }

                    UUID ownershipId = UUID.randomUUID();
                    Instant now = Instant.now();
                    int reused;
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE ownerships
                            SET id=?,owner_uuid=?,purchase_price=?,purchased_at=?,status='ACTIVE'
                            WHERE land_id=? AND status<>'ACTIVE'
                            """)) {
                        update.setString(1, ownershipId.toString());
                        update.setString(2, player.toString());
                        update.setDouble(3, price);
                        update.setLong(4, now.toEpochMilli());
                        update.setString(5, landId);
                        reused = update.executeUpdate();
                    }
                    if (reused == 0) {
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO ownerships(id,land_id,owner_uuid,purchase_price,purchased_at,status) "
                                        + "VALUES(?,?,?,?,?,?)")) {
                            insert.setString(1, ownershipId.toString());
                            insert.setString(2, landId);
                            insert.setString(3, player.toString());
                            insert.setDouble(4, price);
                            insert.setLong(5, now.toEpochMilli());
                            insert.setString(6, "ACTIVE");
                            insert.executeUpdate();
                        }
                    }
                    try (PreparedStatement deleteContract = connection.prepareStatement(
                            "DELETE FROM land_active_contracts WHERE land_id=?");
                         PreparedStatement contract = connection.prepareStatement(
                                 "INSERT INTO land_active_contracts(land_id,contract_type,contract_id) VALUES(?,?,?)");
                         PreparedStatement updateLand = connection.prepareStatement(
                                 "UPDATE lands SET status='OWNED' WHERE id=?")) {
                        deleteContract.setString(1, landId);
                        deleteContract.executeUpdate();
                        contract.setString(1, landId);
                        contract.setString(2, "OWNERSHIP");
                        contract.setString(3, ownershipId.toString());
                        contract.executeUpdate();
                        updateLand.setString(1, landId);
                        updateLand.executeUpdate();
                    }
                    connection.commit();
                    return new OwnershipResult(true, "ownership.success",
                            new Ownership(ownershipId, landId, player, price, now, OwnershipStatus.ACTIVE));
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Purchase failed: " + exception.getMessage());
                return new OwnershipResult(false, "general.error", null);
            }
        });
    }

    private CompletableFuture<Void> cancelUnpaidOwnership(Ownership ownership) {
        return database.runAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement cancel = connection.prepareStatement(
                             "UPDATE ownerships SET status='CANCELLED' WHERE id=? AND status='ACTIVE'");
                     PreparedStatement removeContract = connection.prepareStatement(
                             "DELETE FROM land_active_contracts WHERE land_id=? AND contract_id=?");
                     PreparedStatement releaseLand = connection.prepareStatement(
                             "UPDATE lands SET status='AVAILABLE' WHERE id=? AND status='OWNED'")) {
                    cancel.setString(1, ownership.id().toString());
                    if (cancel.executeUpdate() != 1) {
                        connection.rollback();
                        throw new SQLException("Could not cancel unpaid purchase " + ownership.id());
                    }
                    removeContract.setString(1, ownership.landId());
                    removeContract.setString(2, ownership.id().toString());
                    removeContract.executeUpdate();
                    releaseLand.setString(1, ownership.landId());
                    releaseLand.executeUpdate();
                    connection.commit();
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Could not roll back unpaid purchase: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    @Override
    public CompletableFuture<Optional<Ownership>> getOwnership(String landId) {
        return database.supplyAsync(() -> {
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

    public CompletableFuture<LandActionResult> abandon(UUID player, String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    String contractType;
                    String contractId;
                    try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT contract_type,contract_id FROM land_active_contracts WHERE land_id=?")) {
                        statement.setString(1, landId);
                        try (ResultSet rs = statement.executeQuery()) {
                            if (!rs.next()) return new LandActionResult(false, "general.unknown_land");
                            contractType = rs.getString("contract_type");
                            contractId = rs.getString("contract_id");
                        }
                    }

                    String updateStatus = "RENTAL".equals(contractType)
                            ? "UPDATE rentals SET status='CANCELLED' WHERE id=? AND tenant_uuid=? AND status='ACTIVE'"
                            : "UPDATE ownerships SET status='CANCELLED' WHERE id=? AND owner_uuid=? AND status='ACTIVE'";
                    try (PreparedStatement update = connection.prepareStatement(updateStatus)) {
                        update.setString(1, contractId);
                        update.setString(2, player.toString());
                        if (update.executeUpdate() != 1) {
                            connection.rollback();
                            return new LandActionResult(false, "land.not_owner");
                        }
                    }
                    try (PreparedStatement delete = connection.prepareStatement(
                            "DELETE FROM land_active_contracts WHERE land_id=?");
                         PreparedStatement updateLand = connection.prepareStatement(
                                 "UPDATE lands SET status='AVAILABLE' WHERE id=?");
                         PreparedStatement deleteMembers = connection.prepareStatement(
                                 "DELETE FROM land_members WHERE land_id=?")) {
                        delete.setString(1, landId);
                        delete.executeUpdate();
                        updateLand.setString(1, landId);
                        updateLand.executeUpdate();
                        deleteMembers.setString(1, landId);
                        deleteMembers.executeUpdate();
                    }
                    connection.commit();
                    return new LandActionResult(true, "land.abandon_success");
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Abandon land failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<LandMembersResult> getLandMembers(UUID actor, String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                if (!canManageLand(connection, actor, landId)) {
                    return new LandMembersResult(false, List.of());
                }
                List<LandMember> members = new ArrayList<>();
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT player_uuid,role FROM land_members WHERE land_id=? ORDER BY role,player_uuid")) {
                    statement.setString(1, landId);
                    try (ResultSet rs = statement.executeQuery()) {
                        while (rs.next()) {
                            members.add(new LandMember(UUID.fromString(rs.getString("player_uuid")),
                                    rs.getString("role")));
                        }
                    }
                }
                return new LandMembersResult(true, members);
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land member lookup failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<LandActionResult> setLandMember(
            UUID actor, UUID member, String landId, String role) {
        return database.supplyAsync(() -> {
            if (actor.equals(member)) return new LandActionResult(false, "members.cannot_self");
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (!canManageLand(connection, actor, landId)) {
                        connection.rollback();
                        return new LandActionResult(false, "land.not_owner");
                    }
                    int updated;
                    try (PreparedStatement statement = connection.prepareStatement(
                            "UPDATE land_members SET role=? WHERE land_id=? AND player_uuid=?")) {
                        statement.setString(1, role);
                        statement.setString(2, landId);
                        statement.setString(3, member.toString());
                        updated = statement.executeUpdate();
                    }
                    if (updated == 0) {
                        try (PreparedStatement statement = connection.prepareStatement(
                                "INSERT INTO land_members(land_id,player_uuid,role) VALUES(?,?,?)")) {
                            statement.setString(1, landId);
                            statement.setString(2, member.toString());
                            statement.setString(3, role);
                            statement.executeUpdate();
                        }
                    }
                    connection.commit();
                    return new LandActionResult(true, "members.added");
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Add land member failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<LandActionResult> removeLandMember(UUID actor, UUID member, String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                if (!canManageLand(connection, actor, landId)) {
                    return new LandActionResult(false, "land.not_owner");
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "DELETE FROM land_members WHERE land_id=? AND player_uuid=?")) {
                    statement.setString(1, landId);
                    statement.setString(2, member.toString());
                    if (statement.executeUpdate() == 0) {
                        return new LandActionResult(false, "members.not_found");
                    }
                }
                return new LandActionResult(true, "members.removed");
            } catch (SQLException exception) {
                plugin.getLogger().warning("Remove land member failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    public CompletableFuture<LandActionResult> updateLandMemberRole(
            UUID actor, UUID member, String landId, String role) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                if (!canManageLand(connection, actor, landId)) {
                    return new LandActionResult(false, "land.not_owner");
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE land_members SET role=? WHERE land_id=? AND player_uuid=?")) {
                    statement.setString(1, role);
                    statement.setString(2, landId);
                    statement.setString(3, member.toString());
                    if (statement.executeUpdate() == 0) {
                        return new LandActionResult(false, "members.not_found");
                    }
                }
                return new LandActionResult(true, "members.role_updated");
            } catch (SQLException exception) {
                plugin.getLogger().warning("Update land member role failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    private boolean canManageLand(Connection connection, UUID actor, String landId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM rentals
                WHERE land_id=? AND tenant_uuid=? AND status='ACTIVE'
                UNION ALL
                SELECT 1 FROM ownerships
                WHERE land_id=? AND owner_uuid=? AND status='ACTIVE'
                """)) {
            statement.setString(1, landId);
            statement.setString(2, actor.toString());
            statement.setString(3, landId);
            statement.setString(4, actor.toString());
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    @Override
    public CompletableFuture<TransferResult> transferRental(UUID from, UUID to, String landId) {
        return transferContract(from, to, landId, "RENTAL");
    }

    @Override
    public CompletableFuture<TransferResult> transferOwnership(UUID from, UUID to, String landId) {
        return transferContract(from, to, landId, "OWNERSHIP");
    }

    private CompletableFuture<TransferResult> transferContract(UUID from, UUID to, String landId, String type) {
        return database.supplyAsync(() -> {
            if (from.equals(to)) return new TransferResult(false, "transfer.same_player");
            String table = "RENTAL".equals(type) ? "rentals" : "ownerships";
            String ownerColumn = "RENTAL".equals(type) ? "tenant_uuid" : "owner_uuid";
            String sql = "UPDATE " + table + " SET " + ownerColumn
                    + "=? WHERE land_id=? AND " + ownerColumn + "=? AND status='ACTIVE'";
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    try (PreparedStatement update = connection.prepareStatement(sql)) {
                        update.setString(1, to.toString());
                        update.setString(2, landId);
                        update.setString(3, from.toString());
                        if (update.executeUpdate() != 1) {
                            connection.rollback();
                            return new TransferResult(false, "transfer.rejected");
                        }
                    }
                    try (PreparedStatement clearMembers = connection.prepareStatement(
                            "DELETE FROM land_members WHERE land_id=?")) {
                        clearMembers.setString(1, landId);
                        clearMembers.executeUpdate();
                    }
                    connection.commit();
                    return new TransferResult(true, "transfer.success");
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land transfer failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    @Override
    public boolean hasPermission(UUID player, Location location, LandPermission permission) {
        if (location == null) return true;
        return true;
    }

    @Override
    public CompletableFuture<Boolean> withdraw(UUID player, double amount, String idempotencyKey) {
        return economy.withdraw(player, amount, idempotencyKey);
    }

    @Override
    public CompletableFuture<Boolean> deposit(UUID player, double amount, String idempotencyKey) {
        return economy.deposit(player, amount, idempotencyKey);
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
