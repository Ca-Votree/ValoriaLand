package vn.valoria.land.service;

import vn.valoria.land.api.model.Money;
import vn.valoria.land.api.model.Transaction;
import vn.valoria.land.api.model.TransactionStatus;
import vn.valoria.land.database.AsyncDatabase;
import vn.valoria.land.database.TransactionRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.logging.Logger;
import java.util.function.Consumer;

/**
 * Implements reserve-first Economy Transaction Protocol + Journal + Startup Recovery (spec section 9).
 */
public final class TransactionService {
    @FunctionalInterface
    public interface EconomyGateway {
        CompletableFuture<Boolean> withdraw(UUID player, double amount, String key);

        default CompletableFuture<Boolean> deposit(UUID player, double amount, String key) {
            return CompletableFuture.completedFuture(false);
        }
    }

    @FunctionalInterface
    public interface DomainCommitter {
        void commit(Connection connection, UUID txId) throws SQLException;
    }

    @FunctionalInterface
    public interface PostCommitHook {
        void onComplete(Transaction tx);
    }

    public enum ResolveAction { REFUND, COMMIT, RELEASE }

    public record ExecutionResult(boolean success, String messageKey, Transaction transaction) {}
    public record RecoveryReport(int failedReleased, int manualReview, int rolledForward, int completedStep5, int refunded) {}

    private static final int STRIPE_COUNT = 64;
    private final Object[] landLocks = new Object[STRIPE_COUNT];
    private final ConcurrentHashMap<UUID, Long> lastRequestAt = new ConcurrentHashMap<>();

    private final AsyncDatabase database;
    private final TransactionRepository repository;
    private final EconomyGateway economy;
    private final Executor mainThreadExecutor;
    private final Logger logger;
    private volatile int currencyScale = 2;
    private volatile long rateLimitMillis = 750L;
    private volatile Consumer<Transaction> manualReviewListener = ignored -> {};

    public TransactionService(
            AsyncDatabase database,
            EconomyGateway economy,
            Executor mainThreadExecutor,
            Logger logger) {
        this.database = database;
        this.repository = new TransactionRepository(database);
        this.economy = economy;
        this.mainThreadExecutor = mainThreadExecutor;
        this.logger = logger;
        for (int i = 0; i < STRIPE_COUNT; i++) landLocks[i] = new Object();
    }

    public void configure(int currencyScale, long rateLimitMillis) {
        this.currencyScale = Math.min(Math.max(0, currencyScale), 9);
        this.rateLimitMillis = Math.max(0L, rateLimitMillis);
    }

    public TransactionRepository repository() {
        return repository;
    }

    public void setManualReviewListener(Consumer<Transaction> listener) {
        manualReviewListener = listener == null ? ignored -> {} : listener;
    }

    public boolean checkRateLimit(UUID player) {
        if (player == null || rateLimitMillis <= 0) return true;
        long now = System.currentTimeMillis();
        Long prev = lastRequestAt.get(player);
        if (prev != null && (now - prev) < rateLimitMillis) {
            return false;
        }
        lastRequestAt.put(player, now);
        return true;
    }

    /**
     * Executes a full 5-step reserve-first transaction (spec 9.2):
     * 1. [async/DB] insert tx(CREATED) + reserve contract(RESERVED) -> PROCESSING
     * 2. [main] journal withdraw-intent -> Vault.withdraw
     * 3. [main/async] success -> ECONOMY_COMPLETED; fail -> FAILED + release reservation
     * 4. [async/DB] commit domain work + contract ACTIVE -> DATA_COMMITTED
     * 5. [main] run post-commit hook -> COMPLETED
     */
    public CompletableFuture<ExecutionResult> executeCharge(
            UUID player,
            String landId,
            String contractType,
            String contractId,
            String txType,
            Money amount,
            String idempotencyKey,
            String details,
            boolean reserveContract,
            DomainCommitter domainCommitter,
            PostCommitHook postCommitHook) {
        double majorAmount = amount.toBigDecimal(currencyScale).doubleValue();
        String normLandId = landId == null ? null : landId.toLowerCase(Locale.ROOT);

        return beginReservation(player, normLandId, contractType, contractId, txType,
                majorAmount, idempotencyKey, details, reserveContract)
                .thenCompose(begin -> {
                    if (begin.existing != null) {
                        boolean ok = begin.existing.status() == TransactionStatus.COMPLETED;
                        return CompletableFuture.completedFuture(new ExecutionResult(
                                ok, ok ? "general.success" : "economy.manual_review", begin.existing));
                    }
                    if (!begin.acquired) {
                        return CompletableFuture.completedFuture(new ExecutionResult(
                                false, begin.messageKey, null));
                    }
                    UUID txId = begin.tx.id();
                    if (amount.minorUnits() == 0) {
                        return markEconomyCompletedAndCommit(txId, normLandId, reserveContract,
                                domainCommitter, postCommitHook);
                    }
                    // Step 2: [main thread] record withdraw-intent BEFORE calling Vault
                    return CompletableFuture.supplyAsync(() -> {
                        try {
                            recordWithdrawIntent(txId, player, majorAmount);
                        } catch (SQLException exception) {
                            throw new CompletionException(exception);
                        }
                        return null;
                    }, mainThreadExecutor).thenCompose(ignored ->
                            economy.withdraw(player, majorAmount, idempotencyKey)
                                    .handle((paid, err) -> err == null && Boolean.TRUE.equals(paid))
                                    .thenCompose(paid -> {
                                        if (!paid) {
                                            return markWithdrawFailed(txId, normLandId, reserveContract)
                                                    .thenApply(tx -> new ExecutionResult(
                                                            false, "economy.insufficient_balance", tx));
                                        }
                                        return markEconomyCompletedAndCommit(txId, normLandId, reserveContract,
                                                domainCommitter, postCommitHook);
                                    }));
                });
    }

    public CompletableFuture<ExecutionResult> executeRefund(
            UUID player,
            String landId,
            String txType,
            Money amount,
            String idempotencyKey,
            String details) {
        double majorAmount = amount.toBigDecimal(currencyScale).doubleValue();
        UUID txId = UUID.randomUUID();
        long now = Instant.now().toEpochMilli();
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    insertTransactionRow(connection, txId, idempotencyKey, player, landId,
                            txType, majorAmount, currencyScale, TransactionStatus.REFUND_PENDING, now, details);
                    TransactionRepository.appendJournal(connection, txId, "REFUND_CREATED", details);
                    connection.commit();
                } catch (SQLException e) {
                    connection.rollback();
                    throw e;
                }
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
            return null;
        }).thenCompose(ignored -> economy.deposit(player, majorAmount, idempotencyKey)
                .handle((ok, err) -> err == null && Boolean.TRUE.equals(ok))
                .thenCompose(ok -> database.supplyAsync(() -> {
                    try (Connection connection = database.getConnection()) {
                        return inTransaction(connection, c -> {
                            TransactionStatus next = ok ? TransactionStatus.REFUNDED : TransactionStatus.MANUAL_REVIEW;
                            updateTxStatus(c, txId, next, ok ? null : "Refund deposit failed");
                            TransactionRepository.appendJournal(c, txId, next.name(), details);
                            Transaction tx = findTxById(c, txId).orElse(null);
                            return new ExecutionResult(ok,
                                    ok ? "general.success" : "economy.refund_failed", tx);
                        });
                    } catch (SQLException e) {
                        throw new CompletionException(e);
                    }
                })));
    }

    /**
     * Startup recovery implementing spec table 9.3.
     */
    public CompletableFuture<RecoveryReport> recoverIncomplete(
            java.util.function.Function<Transaction, Optional<DomainCommitter>> rollForwardFactory,
            PostCommitHook postCommitHook) {
        return repository.findIncomplete().thenComposeAsync(incomplete -> {
            int failedReleased = 0;
            int manualReview = 0;
            int rolledForward = 0;
            int completedStep5 = 0;
            int refunded = 0;

            for (Transaction tx : incomplete) {
                try {
                    switch (tx.status()) {
                        case CREATED, PROCESSING -> {
                            boolean hasIntent;
                            try (Connection connection = database.getConnection()) {
                                hasIntent = TransactionRepository.hasJournalEntry(connection, tx.id(), "WITHDRAW_INTENT");
                            }
                            if (!hasIntent) {
                                markWithdrawFailed(tx.id(), tx.landId(), true).join();
                                failedReleased++;
                            } else {
                                try (Connection connection = database.getConnection()) {
                                    inTransaction(connection, c -> {
                                        updateTxStatus(c, tx.id(), TransactionStatus.MANUAL_REVIEW,
                                                "Crash occurred after withdraw-intent without confirmed result");
                                        TransactionRepository.appendJournal(c, tx.id(), "MANUAL_REVIEW",
                                                "Uncertain Vault outcome after crash");
                                        return null;
                                    });
                                }
                                logger.severe("[TransactionRecovery] MANUAL_REVIEW required for tx " + tx.id()
                                        + " (land=" + tx.landId() + ", player=" + tx.player() + ")");
                                manualReviewListener.accept(tx);
                                manualReview++;
                            }
                        }
                        case ECONOMY_COMPLETED -> {
                            Optional<DomainCommitter> committer = rollForwardFactory.apply(tx);
                            if (committer.isPresent()) {
                                ExecutionResult res = commitStep4And5(tx.id(), tx.landId(), true,
                                        committer.get(), postCommitHook).join();
                                if (res.success()) {
                                    rolledForward++;
                                } else {
                                    markRefundPending(tx.id()).join();
                                    if (attemptRefund(tx).join()) refunded++;
                                    else manualReview++;
                                }
                            } else {
                                markRefundPending(tx.id()).join();
                                if (attemptRefund(tx).join()) refunded++;
                                else manualReview++;
                            }
                        }
                        case DATA_COMMITTED -> {
                            runStep5(tx.id(), postCommitHook).join();
                            completedStep5++;
                        }
                        case REFUND_PENDING -> {
                            if (attemptRefund(tx).join()) refunded++;
                            else manualReview++;
                        }
                        default -> {}
                    }
                } catch (Exception exception) {
                    logger.severe("[TransactionRecovery] Error recovering tx " + tx.id() + ": " + exception.getMessage());
                }
            }
            return CompletableFuture.completedFuture(
                    new RecoveryReport(failedReleased, manualReview, rolledForward, completedStep5, refunded));
        });
    }

    public CompletableFuture<Boolean> resolve(UUID txId, ResolveAction action) {
        return resolve(txId, action, null, false, null);
    }

    public CompletableFuture<Boolean> resolve(UUID txId, ResolveAction action,
                                               DomainCommitter committer, boolean reserveContract,
                                               PostCommitHook postCommitHook) {
        return repository.findById(txId).thenCompose(opt -> {
            if (opt.isEmpty()) return CompletableFuture.completedFuture(false);
            Transaction tx = opt.get();
            return switch (action) {
                case REFUND -> {
                    if (tx.player() == null || (tx.status() != TransactionStatus.MANUAL_REVIEW
                            && tx.status() != TransactionStatus.REFUND_PENDING
                            && tx.status() != TransactionStatus.ECONOMY_COMPLETED)) {
                        yield CompletableFuture.completedFuture(false);
                    }
                    yield economy.deposit(tx.player(), tx.amount(), "resolve-refund:" + tx.id())
                            .handle((ok, err) -> err == null && Boolean.TRUE.equals(ok))
                            .thenCompose(ok -> database.supplyAsync(() -> {
                                try (Connection c = database.getConnection()) {
                                    return inTransaction(c, connection -> {
                                        if (!ok) {
                                            updateTxStatus(connection, txId, TransactionStatus.MANUAL_REVIEW,
                                                    "Admin refund attempt failed");
                                            TransactionRepository.appendJournal(
                                                    connection, txId, "MANUAL_REVIEW", "Admin refund failed");
                                            return false;
                                        }
                                        updateTxStatus(connection, txId, TransactionStatus.REFUNDED,
                                                "Resolved by admin: refund");
                                        releaseReservation(connection, tx.landId(), txId);
                                        TransactionRepository.appendJournal(
                                                connection, txId, "ADMIN_RESOLVED_REFUND", "");
                                        return true;
                                    });
                                } catch (SQLException e) {
                                    throw new CompletionException(e);
                                }
                            })).thenApply(resolved -> {
                                if (!resolved) repository.findById(txId).thenAccept(found ->
                                        found.ifPresent(manualReviewListener));
                                return resolved;
                            });
                }
                case COMMIT -> {
                    if (tx.status() == TransactionStatus.DATA_COMMITTED) {
                        yield runStep5(txId, postCommitHook).thenApply(ignored -> true);
                    }
                    if (committer == null || (tx.status() != TransactionStatus.MANUAL_REVIEW
                            && tx.status() != TransactionStatus.ECONOMY_COMPLETED)) {
                        yield CompletableFuture.completedFuture(false);
                    }
                    yield commitStep4And5(txId, tx.landId(), reserveContract, committer, postCommitHook)
                            .thenApply(ExecutionResult::success);
                }
                case RELEASE -> database.supplyAsync(() -> {
                    if (tx.status() != TransactionStatus.MANUAL_REVIEW) return false;
                    try (Connection c = database.getConnection()) {
                        return inTransaction(c, connection -> {
                            updateTxStatus(connection, txId, TransactionStatus.FAILED, "Released by admin");
                            releaseReservation(connection, tx.landId(), txId);
                            TransactionRepository.appendJournal(
                                    connection, txId, "ADMIN_RESOLVED_RELEASE", "");
                            return true;
                        });
                    } catch (SQLException e) {
                        throw new CompletionException(e);
                    }
                });
            };
        });
    }

    private record BeginResult(boolean acquired, String messageKey, Transaction tx, Transaction existing) {}

    private CompletableFuture<BeginResult> beginReservation(
            UUID player, String landId, String contractType, String contractId,
            String txType, double majorAmount, String idempotencyKey, String details, boolean reserveContract) {
        return database.supplyAsync(() -> {
            Object stripe = landId == null ? new Object() : landLocks[(landId.hashCode() & 0x7fffffff) % STRIPE_COUNT];
            synchronized (stripe) {
                try (Connection connection = database.getConnection()) {
                    connection.setAutoCommit(false);
                    try {
                        Optional<Transaction> existing = findTxByKey(connection, idempotencyKey);
                        if (existing.isPresent()) {
                            connection.rollback();
                            return new BeginResult(false, null, null, existing.get());
                        }
                        UUID txId = UUID.randomUUID();
                        long now = Instant.now().toEpochMilli();
                        insertTransactionRow(connection, txId, idempotencyKey, player, landId,
                                txType, majorAmount, currencyScale, TransactionStatus.CREATED, now, details);
                        TransactionRepository.appendJournal(connection, txId, "CREATED", details);

                        if (reserveContract && landId != null) {
                            try (PreparedStatement reserve = connection.prepareStatement(
                                    "INSERT INTO land_active_contracts(land_id,contract_type,contract_id,state,tx_id) "
                                            + "VALUES(?,?,?,'RESERVED',?)")) {
                                reserve.setString(1, landId);
                                reserve.setString(2, contractType);
                                reserve.setString(3, contractId);
                                reserve.setString(4, txId.toString());
                                reserve.executeUpdate();
                            } catch (SQLException uniqueConflict) {
                                connection.rollback();
                                return new BeginResult(false, "rental.already_active", null, null);
                            }
                        }

                        updateTxStatus(connection, txId, TransactionStatus.PROCESSING, null);
                        TransactionRepository.appendJournal(connection, txId, "PROCESSING", "");
                        connection.commit();

                        Transaction tx = new Transaction(txId, idempotencyKey, player, landId, txType,
                                majorAmount, currencyScale, TransactionStatus.PROCESSING,
                                Instant.ofEpochMilli(now), null, null, details);
                        return new BeginResult(true, null, tx, null);
                    } catch (SQLException exception) {
                        connection.rollback();
                        throw exception;
                    } finally {
                        connection.setAutoCommit(true);
                    }
                } catch (SQLException exception) {
                    throw new CompletionException(exception);
                }
            }
        });
    }

    private void recordWithdrawIntent(UUID txId, UUID player, double amount) throws SQLException {
        try (Connection connection = database.getConnection()) {
            TransactionRepository.appendJournal(connection, txId, "WITHDRAW_INTENT",
                    "player=" + player + ",amount=" + amount);
        }
    }

    private CompletableFuture<Transaction> markWithdrawFailed(UUID txId, String landId, boolean releaseContract) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    updateTxStatus(connection, txId, TransactionStatus.FAILED, "Economy withdrawal failed");
                    TransactionRepository.appendJournal(connection, txId, "WITHDRAW_FAILED", "");
                    if (releaseContract && landId != null) {
                        releaseReservation(connection, landId, txId);
                    }
                    connection.commit();
                    return findTxById(connection, txId).orElse(null);
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                } finally {
                    connection.setAutoCommit(true);
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        });
    }

    private CompletableFuture<ExecutionResult> markEconomyCompletedAndCommit(
            UUID txId, String landId, boolean reserveContract,
            DomainCommitter committer, PostCommitHook postCommitHook) {
        return database.runAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    updateTxStatus(connection, txId, TransactionStatus.ECONOMY_COMPLETED, null);
                    TransactionRepository.appendJournal(connection, txId, "ECONOMY_COMPLETED", "");
                    connection.commit();
                } catch (SQLException e) {
                    connection.rollback();
                    throw e;
                } finally {
                    connection.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        }).thenCompose(ignored -> commitStep4And5(txId, landId, reserveContract, committer, postCommitHook));
    }

    private CompletableFuture<ExecutionResult> commitStep4And5(
            UUID txId, String landId, boolean reserveContract,
            DomainCommitter committer, PostCommitHook postCommitHook) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    committer.commit(connection, txId);
                    if (reserveContract && landId != null) {
                        try (PreparedStatement activate = connection.prepareStatement(
                                "UPDATE land_active_contracts SET state='ACTIVE' WHERE land_id=? AND tx_id=?")) {
                            activate.setString(1, landId);
                            activate.setString(2, txId.toString());
                            activate.executeUpdate();
                        }
                    }
                    updateTxStatus(connection, txId, TransactionStatus.DATA_COMMITTED, null);
                    TransactionRepository.appendJournal(connection, txId, "DATA_COMMITTED", "");
                    connection.commit();
                    return true;
                } catch (Exception exception) {
                    connection.rollback();
                    logger.severe("Transaction commit step 4 failed for tx " + txId + ": " + exception.getMessage());
                    return false;
                } finally {
                    connection.setAutoCommit(true);
                }
            } catch (SQLException exception) {
                throw new CompletionException(exception);
            }
        }).thenCompose(committed -> {
            if (!committed) {
                return markRefundPending(txId).thenCompose(tx -> attemptRefund(tx).thenApply(refunded ->
                        new ExecutionResult(false, refunded ? "general.error" : "economy.refund_failed", tx)));
            }
            return runStep5(txId, postCommitHook).thenApply(tx -> new ExecutionResult(true, "general.success", tx));
        });
    }

    private CompletableFuture<Transaction> runStep5(UUID txId, PostCommitHook postCommitHook) {
        return repository.findById(txId).thenCompose(opt -> CompletableFuture.supplyAsync(() -> {
            Transaction tx = opt.orElse(null);
            if (tx != null && postCommitHook != null) {
                postCommitHook.onComplete(tx);
            }
            return tx;
        }, mainThreadExecutor)).thenCompose(tx -> database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                return inTransaction(connection, c -> {
                    updateTxStatus(c, txId, TransactionStatus.COMPLETED, null);
                    TransactionRepository.appendJournal(c, txId, "COMPLETED", "");
                    return findTxById(c, txId).orElse(tx);
                });
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        }));
    }

    private CompletableFuture<Transaction> markRefundPending(UUID txId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                return inTransaction(connection, c -> {
                    updateTxStatus(c, txId, TransactionStatus.REFUND_PENDING,
                            "Commit failed after payment");
                    TransactionRepository.appendJournal(c, txId, "REFUND_PENDING", "");
                    Transaction tx = findTxById(c, txId).orElse(null);
                    if (tx != null && tx.landId() != null) {
                        releaseReservation(c, tx.landId(), txId);
                    }
                    return tx;
                });
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        });
    }

    private CompletableFuture<Boolean> attemptRefund(Transaction tx) {
        if (tx == null || tx.player() == null) return CompletableFuture.completedFuture(false);
        return economy.deposit(tx.player(), tx.amount(), "tx-refund:" + tx.id())
                .handle((ok, err) -> err == null && Boolean.TRUE.equals(ok))
                .thenCompose(ok -> database.supplyAsync(() -> {
                    try (Connection connection = database.getConnection()) {
                        return inTransaction(connection, c -> {
                            TransactionStatus status = ok
                                    ? TransactionStatus.REFUNDED : TransactionStatus.MANUAL_REVIEW;
                            updateTxStatus(c, tx.id(), status, ok ? "Auto-refunded" : "Auto-refund failed");
                            TransactionRepository.appendJournal(c, tx.id(), status.name(), "");
                            return ok;
                        });
                    } catch (SQLException e) {
                        throw new CompletionException(e);
                    }
                })).thenApply(refunded -> {
                    if (!refunded) {
                        repository.findById(tx.id()).thenAccept(found ->
                                found.ifPresent(manualReviewListener));
                    }
                    return refunded;
                });
    }

    private static Optional<Transaction> findTxByKey(Connection connection, String key) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT * FROM transactions WHERE idempotency_key=?")) {
            stmt.setString(1, key);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(readTransaction(rs));
            }
        }
    }

    private static Optional<Transaction> findTxById(Connection connection, UUID txId) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("SELECT * FROM transactions WHERE id=?")) {
            stmt.setString(1, txId.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(readTransaction(rs)) : Optional.empty();
            }
        }
    }

    private static Transaction readTransaction(ResultSet rs) throws SQLException {
        String player = rs.getString("player_uuid");
        long completedAt = rs.getLong("completed_at");
        Instant completed = rs.wasNull() ? null : Instant.ofEpochMilli(completedAt);
        return new Transaction(
                UUID.fromString(rs.getString("id")),
                rs.getString("idempotency_key"),
                player == null ? null : UUID.fromString(player),
                rs.getString("land_id"),
                rs.getString("transaction_type"),
                rs.getDouble("amount"),
                rs.getInt("currency_scale"),
                TransactionStatus.valueOf(rs.getString("status")),
                Instant.ofEpochMilli(rs.getLong("created_at")),
                completed,
                rs.getString("failure_reason"),
                rs.getString("details"));
    }

    private static <T> T inTransaction(Connection connection, SqlWork<T> work) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        if (autoCommit) {
            connection.setAutoCommit(false);
        }
        try {
            T result = work.run(connection);
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException exception) {
            connection.rollback();
            throw exception;
        } finally {
            if (autoCommit) {
                connection.setAutoCommit(true);
            }
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection connection) throws SQLException;
    }

    private static void insertTransactionRow(
            Connection connection, UUID txId, String idempotencyKey, UUID player, String landId,
            String txType, double amount, int scale, TransactionStatus status, long now, String details)
            throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement("""
                INSERT INTO transactions(id, idempotency_key, player_uuid, land_id, transaction_type,
                    amount, currency_scale, status, created_at, updated_at, details)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """)) {
            stmt.setString(1, txId.toString());
            stmt.setString(2, idempotencyKey);
            stmt.setString(3, player == null ? null : player.toString());
            stmt.setString(4, landId);
            stmt.setString(5, txType);
            stmt.setDouble(6, amount);
            stmt.setInt(7, scale);
            stmt.setString(8, status.name());
            stmt.setLong(9, now);
            stmt.setLong(10, now);
            stmt.setString(11, details);
            stmt.executeUpdate();
        }
    }

    private static void updateTxStatus(Connection connection, UUID txId, TransactionStatus status, String reason)
            throws SQLException {
        long now = Instant.now().toEpochMilli();
        boolean terminal = status == TransactionStatus.COMPLETED || status == TransactionStatus.FAILED
                || status == TransactionStatus.REFUNDED;
        try (PreparedStatement stmt = connection.prepareStatement("""
                UPDATE transactions SET status=?, failure_reason=?, updated_at=?,
                    completed_at=CASE WHEN ? THEN ? ELSE completed_at END
                WHERE id=?
                """)) {
            stmt.setString(1, status.name());
            stmt.setString(2, reason);
            stmt.setLong(3, now);
            stmt.setBoolean(4, terminal);
            stmt.setLong(5, now);
            stmt.setString(6, txId.toString());
            stmt.executeUpdate();
        }
    }

    private static void releaseReservation(Connection connection, String landId, UUID txId) throws SQLException {
        if (landId == null) return;
        try (PreparedStatement stmt = connection.prepareStatement(
                "DELETE FROM land_active_contracts WHERE land_id=? AND tx_id=? AND state='RESERVED'")) {
            stmt.setString(1, landId);
            stmt.setString(2, txId.toString());
            stmt.executeUpdate();
        }
    }
}
