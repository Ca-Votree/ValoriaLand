package vn.valoria.land.service;

import vn.valoria.land.api.TransferResult;
import vn.valoria.land.api.model.LandStatus;
import vn.valoria.land.api.model.LandTransfer;
import vn.valoria.land.api.model.Money;
import vn.valoria.land.api.model.TransferStatus;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.AsyncDatabase;
import vn.valoria.land.database.TransferRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Handles V2.1 two-step Land Transfers (request -> accept/reject/cancel/expire) with TransactionService + limits.
 */
public final class TransferService {
    private final AsyncDatabase database;
    private final ConfigManager configManager;
    private final TransactionService transactionService;
    private final LimitService limitService;
    private final TransferRepository transferRepository;
    private final ConcurrentHashMap<UUID, Long> cooldowns = new ConcurrentHashMap<>();

    public TransferService(
            AsyncDatabase database,
            ConfigManager configManager,
            TransactionService transactionService,
            LimitService limitService) {
        this.database = database;
        this.configManager = configManager;
        this.transactionService = transactionService;
        this.limitService = limitService;
        this.transferRepository = new TransferRepository(database);
    }

    public CompletableFuture<TransferResult> requestTransfer(
            UUID from, UUID to, String landId, Set<String> recipientLimitGroups, boolean recipientBypassLimits) {
        if (!configManager.transferEnabled()) {
            return CompletableFuture.completedFuture(new TransferResult(false, "transfer.disabled"));
        }
        if (from.equals(to)) {
            return CompletableFuture.completedFuture(new TransferResult(false, "transfer.same_player"));
        }
        String normId = landId.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        long cdMillis = configManager.transferCooldownSeconds() * 1000L;
        Long prev = cooldowns.get(from);
        if (prev != null && (now - prev) < cdMillis) {
            return CompletableFuture.completedFuture(new TransferResult(false, "transfer.cooldown"));
        }

        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                try (PreparedStatement stmt = connection.prepareStatement("""
                        SELECT l.status, l.type, l.world_name, l.area, l.rental_deposit,
                               r.tenant_uuid, r.deposit AS r_deposit, r.price AS r_price,
                               o.owner_uuid, o.purchase_price AS o_price
                        FROM lands l
                        LEFT JOIN rentals r ON r.land_id=l.id AND r.status='ACTIVE'
                        LEFT JOIN ownerships o ON o.land_id=l.id AND o.status='ACTIVE'
                        WHERE LOWER(l.id)=?
                        """)) {
                    stmt.setString(1, normId);
                    try (ResultSet rs = stmt.executeQuery()) {
                        if (!rs.next()) return new Object[]{ "land.unavailable" };
                        LandStatus status = LandStatus.valueOf(rs.getString("status"));
                        if (status != LandStatus.RENTED && status != LandStatus.OWNED) {
                            return new Object[]{ "land.unavailable" };
                        }
                        String holder = status == LandStatus.RENTED ? rs.getString("tenant_uuid") : rs.getString("owner_uuid");
                        if (holder == null || !holder.equals(from.toString())) {
                            return new Object[]{ "land.not_owner" };
                        }
                        return new Object[]{
                                null, status, rs.getString("type"), rs.getString("world_name"),
                                rs.getLong("area"),
                                status == LandStatus.RENTED ? rs.getDouble("r_price") : rs.getDouble("o_price"),
                                status == LandStatus.RENTED ? rs.getDouble("r_deposit") : 0.0
                        };
                    }
                }
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        }).thenCompose(info -> {
            if (info[0] != null) {
                return CompletableFuture.completedFuture(new TransferResult(false, (String) info[0]));
            }
            LandStatus status = (LandStatus) info[1];
            String type = (String) info[2];
            String world = (String) info[3];
            long area = (Long) info[4];
            double basePrice = (Double) info[5];
            double deposit = (Double) info[6];

            return limitService.checkAcquire(to, status == LandStatus.RENTED, type, world, area,
                    recipientLimitGroups, recipientBypassLimits).thenCompose(limitCheck -> {
                if (!limitCheck.allowed()) {
                    return CompletableFuture.completedFuture(new TransferResult(false, limitCheck.messageKey()));
                }
                int scale = configManager.currencyScale();
                Money fixedFee = configManager.transferFixedFee();
                BigDecimal pctFee = BigDecimal.valueOf(basePrice)
                        .multiply(BigDecimal.valueOf(configManager.transferFeePercent()))
                        .divide(BigDecimal.valueOf(100), scale, RoundingMode.HALF_UP);
                Money fee = fixedFee.add(Money.of(pctFee, scale));
                Money depositMoney = Money.of(BigDecimal.valueOf(Math.max(0.0, deposit))
                        .setScale(scale, RoundingMode.HALF_UP), scale);

                LandTransfer transfer = new LandTransfer(
                        UUID.randomUUID(), normId, from, to,
                        status == LandStatus.RENTED ? "RENTAL" : "OWNERSHIP",
                        TransferStatus.PENDING,
                        fee.minorUnits(), 0L, depositMoney.minorUnits(),
                        Instant.now().plusSeconds(configManager.transferExpirationSeconds()),
                        Instant.now(), null);
                return transferRepository.insert(transfer).thenApply(ignored -> {
                    cooldowns.put(from, System.currentTimeMillis());
                    return new TransferResult(true, "transfer.requested");
                });
            });
        });
    }

    public CompletableFuture<TransferResult> acceptTransfer(
            UUID recipient, UUID transferId,
            Set<String> recipientLimitGroups, boolean recipientBypassLimits,
            TransactionService.PostCommitHook postCommitHook) {
        return transferRepository.findById(transferId).thenCompose(opt -> {
            if (opt.isEmpty()) return CompletableFuture.completedFuture(new TransferResult(false, "transfer.rejected"));
            LandTransfer transfer = opt.get();
            if (!transfer.toUuid().equals(recipient) || transfer.status() != TransferStatus.PENDING) {
                return CompletableFuture.completedFuture(new TransferResult(false, "transfer.rejected"));
            }
            if (transfer.expiresAt() != null && transfer.expiresAt().isBefore(Instant.now())) {
                transferRepository.updateStatus(transferId, TransferStatus.PENDING, TransferStatus.EXPIRED, null);
                return CompletableFuture.completedFuture(new TransferResult(false, "transfer.expired"));
            }

            Money fee = Money.ofMinorUnits(transfer.feeMinor());
            boolean chargeNewDeposit = "RENTAL".equals(transfer.transferType())
                    && "REFUND_OLD_CHARGE_NEW".equals(configManager.depositOnTransfer())
                    && transfer.depositMinor() > 0;
            Money totalCharge = chargeNewDeposit ? fee.add(Money.ofMinorUnits(transfer.depositMinor())) : fee;

            return transactionService.executeCharge(
                    recipient,
                    transfer.landId(),
                    transfer.transferType(),
                    transfer.id().toString(),
                    "TRANSFER",
                    totalCharge,
                    "transfer-accept:" + transfer.id(),
                    "Transfer " + transfer.landId() + " from " + transfer.fromUuid() + " to " + recipient,
                    false,
                    (connection, txId) -> {
                        boolean rental = "RENTAL".equals(transfer.transferType());
                        String table = rental ? "rentals" : "ownerships";
                        String col = rental ? "tenant_uuid" : "owner_uuid";
                        try (PreparedStatement upd = connection.prepareStatement(
                                "UPDATE " + table + " SET " + col + "=? WHERE land_id=? AND " + col + "=? AND status='ACTIVE'")) {
                            upd.setString(1, recipient.toString());
                            upd.setString(2, transfer.landId());
                            upd.setString(3, transfer.fromUuid().toString());
                            if (upd.executeUpdate() != 1) {
                                throw new SQLException("Source contract no longer active");
                            }
                        }
                        if (rental) {
                            try (PreparedStatement setFrom = connection.prepareStatement(
                                    "UPDATE rentals SET transferred_from=? WHERE land_id=? AND status='ACTIVE'")) {
                                setFrom.setString(1, transfer.fromUuid().toString());
                                setFrom.setString(2, transfer.landId());
                                setFrom.executeUpdate();
                            }
                        }
                        try (PreparedStatement clearMembers = connection.prepareStatement(
                                "DELETE FROM land_members WHERE land_id=?")) {
                            clearMembers.setString(1, transfer.landId());
                            clearMembers.executeUpdate();
                        }
                        try (PreparedStatement markCompleted = connection.prepareStatement(
                                "UPDATE land_transfers SET status='COMPLETED', accepted_at=? WHERE id=?")) {
                            markCompleted.setLong(1, Instant.now().toEpochMilli());
                            markCompleted.setString(2, transfer.id().toString());
                            markCompleted.executeUpdate();
                        }
                    },
                    postCommitHook
            ).thenCompose(exec -> {
                if (!exec.success()) {
                    transferRepository.updateStatus(transfer.id(), TransferStatus.PENDING, TransferStatus.FAILED, null);
                    return CompletableFuture.completedFuture(new TransferResult(false, exec.messageKey()));
                }
                if (chargeNewDeposit) {
                    Money refundDeposit = Money.ofMinorUnits(transfer.depositMinor());
                    return transactionService.executeRefund(transfer.fromUuid(), transfer.landId(),
                                    "TRANSFER_DEPOSIT_REFUND", refundDeposit,
                                    "transfer-deposit-refund:" + transfer.id(), "Deposit refund on transfer")
                            .thenApply(r -> new TransferResult(true, "transfer.accepted"));
                }
                return CompletableFuture.completedFuture(new TransferResult(true, "transfer.accepted"));
            });
        });
    }

    public CompletableFuture<TransferResult> rejectTransfer(UUID recipient, UUID transferId) {
        return transferRepository.findById(transferId).thenCompose(opt -> {
            if (opt.isEmpty() || !opt.get().toUuid().equals(recipient)) {
                return CompletableFuture.completedFuture(new TransferResult(false, "transfer.rejected"));
            }
            return transferRepository.updateStatus(transferId, TransferStatus.PENDING, TransferStatus.REJECTED, null)
                    .thenApply(ok -> new TransferResult(ok, ok ? "transfer.rejected" : "transfer.rejected"));
        });
    }

    public CompletableFuture<TransferResult> cancelTransfer(UUID initiator, UUID transferId) {
        return transferRepository.findById(transferId).thenCompose(opt -> {
            if (opt.isEmpty() || !opt.get().fromUuid().equals(initiator)) {
                return CompletableFuture.completedFuture(new TransferResult(false, "transfer.rejected"));
            }
            return transferRepository.updateStatus(transferId, TransferStatus.PENDING, TransferStatus.CANCELLED, null)
                    .thenApply(ok -> new TransferResult(ok, ok ? "transfer.cancelled" : "transfer.rejected"));
        });
    }

    public CompletableFuture<List<LandTransfer>> getIncoming(UUID recipient) {
        return transferRepository.findPendingForRecipient(recipient);
    }

    public CompletableFuture<Integer> expireStale() {
        return transferRepository.expireOlderThan(Instant.now().toEpochMilli());
    }
}
