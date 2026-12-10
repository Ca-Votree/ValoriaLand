package vn.valoria.land.service;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import vn.valoria.land.api.*;
import vn.valoria.land.api.event.*;
import vn.valoria.land.api.model.*;
import vn.valoria.land.configuration.ConfigManager;
import vn.valoria.land.database.BlockRulesRepository;
import vn.valoria.land.database.DatabaseManager;
import vn.valoria.land.database.LandRepository;
import vn.valoria.land.database.NameCacheRepository;
import vn.valoria.land.database.PlayerPreferenceRepository;
import vn.valoria.land.geometry.PolygonGeometry;
import vn.valoria.land.geometry.RectangleGeometry;
import vn.valoria.land.geometry.SpatialIndex;
import vn.valoria.land.pricing.PricingService;
import vn.valoria.land.rules.BlockKeyRegistry;
import vn.valoria.land.rules.BlockRulesService;
import vn.valoria.land.rules.PatternParser;
import vn.valoria.land.rules.ProviderRegistry;
import vn.valoria.land.rules.RolePermissionService;
import vn.valoria.land.util.Sync;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.logging.Level;

public final class ValoriaLandApiImpl implements ValoriaLandAPI, LandAPI, RentalAPI, OwnershipAPI,
        TransferAPI, PermissionAPI, EconomyAPI, TransactionAPI, LandTypeAPI {
    public record LandMember(UUID playerId, String role) {}
    public record LandActionResult(boolean success, String messageKey) {}
    public record LandMembersResult(boolean authorized, List<LandMember> members) {
        public LandMembersResult { members = List.copyOf(members); }
    }
    public record LandSummary(Land land, Optional<UUID> holderUuid, Optional<Instant> rentalExpiresAt) {}
    public record RegionAccess(Land land, UUID holder, Set<UUID> members) {
        public RegionAccess { members = Set.copyOf(members); }
    }

    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final ConfigManager configManager;
    private final EconomyService economy;
    private final SpatialIndex spatialIndex;
    private final BlockKeyRegistry blockKeyRegistry;
    private final ProviderRegistry providerRegistry;
    private final BlockRulesService blockRulesService;
    private final RolePermissionService rolePermissionService;
    private final TransactionService transactionService;
    private final LimitService limitService;
    private final TransferService transferService;
    private final LandRepository landRepository;
    private final BlockRulesRepository blockRulesRepository;
    private final PlayerPreferenceRepository preferenceRepository;
    private final NameCacheRepository nameCacheRepository;
    private final DiscordWebhookService discordWebhookService;
    private final Set<String> landTypes = ConcurrentHashMap.newKeySet();
    private final Map<String, Land> landSnapshot = new ConcurrentHashMap<>();
    private final Map<String, UUID> activeHolderCache = new ConcurrentHashMap<>();
    private final Map<String, Instant> activeRentalExpiryCache = new ConcurrentHashMap<>();
    private final Map<String, Map<UUID, LandRole>> memberRoleCache = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> playerMembershipCache = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerThemeCache = new ConcurrentHashMap<>();
    private volatile RegionSyncPort regionSyncPort = RegionSyncPort.NOOP;
    private volatile PricingService pricing;

    public ValoriaLandApiImpl(JavaPlugin plugin, DatabaseManager database,
                              ConfigManager configManager, EconomyService economy) {
        this.plugin = plugin;
        this.database = database;
        this.configManager = configManager;
        this.economy = economy;
        this.spatialIndex = new SpatialIndex();
        this.blockKeyRegistry = new BlockKeyRegistry();
        this.providerRegistry = new ProviderRegistry(blockKeyRegistry);
        this.blockRulesService = new BlockRulesService(blockKeyRegistry, providerRegistry, plugin.getLogger());
        this.rolePermissionService = new RolePermissionService();
        Executor mainExec = command -> Sync.main(plugin, command);
        this.transactionService = new TransactionService(database, new TransactionService.EconomyGateway() {
            @Override
            public CompletableFuture<Boolean> withdraw(UUID player, double amount, String key) {
                return economy.withdraw(player, amount, key);
            }

            @Override
            public CompletableFuture<Boolean> deposit(UUID player, double amount, String key) {
                return economy.deposit(player, amount, key);
            }
        }, mainExec, plugin.getLogger());
        this.limitService = new LimitService(configManager, database);
        this.transferService = new TransferService(database, configManager, transactionService, limitService);
        this.landRepository = new LandRepository(database);
        this.blockRulesRepository = new BlockRulesRepository(database);
        this.preferenceRepository = new PlayerPreferenceRepository(database);
        this.nameCacheRepository = new NameCacheRepository(database);
        this.discordWebhookService = new DiscordWebhookService(configManager, plugin.getLogger());
        reloadPricing();
        reloadConfigDerivedState();
        landTypes.addAll(Set.of("residential", "business", "farming", "industrial"));
    }

    public void reloadConfigDerivedState() {
        transactionService.configure(configManager.currencyScale(), configManager.txRateLimitMillis());
        rolePermissionService.load(configManager.settings("protection"));
        blockRulesService.configureSources(
                () -> configManager.settings("block-rules"),
                () -> {
                    Map<String, org.bukkit.configuration.file.YamlConfiguration> map = new HashMap<>();
                    for (String type : landTypes) map.put(type, configManager.landType(type));
                    return map;
                },
                () -> blockRulesRepository.loadAllLandRules().join(),
                id -> Optional.ofNullable(landSnapshot.get(id.toLowerCase(Locale.ROOT))).map(Land::type).orElse("residential"),
                id -> Optional.ofNullable(landSnapshot.get(id.toLowerCase(Locale.ROOT))).map(Land::worldName).orElse("world")
        );
    }

    public CompletableFuture<Void> warmUpCaches() {
        return database.supplyAsync(() -> {
            Map<String, LandGeometry> geometries = new HashMap<>();
            Map<String, Land> lands = new HashMap<>();
            Map<String, UUID> holders = new HashMap<>();
            Map<String, Instant> expiries = new HashMap<>();
            Map<String, Map<UUID, LandRole>> members = new HashMap<>();
            Map<UUID, Set<String>> memberships = new HashMap<>();
            try (Connection connection = database.getConnection()) {
                try (PreparedStatement stmt = connection.prepareStatement("""
                        SELECT l.*, p.rental_price_minor, p.sale_price_minor,
                               s.world_name AS spawn_world, s.x AS spawn_x, s.y AS spawn_y,
                               s.z AS spawn_z, s.yaw AS spawn_yaw, s.pitch AS spawn_pitch,
                               r.tenant_uuid, r.expires_at AS rental_expires_at, o.owner_uuid
                        FROM lands l
                        LEFT JOIN land_pricing p ON p.land_id=l.id
                        LEFT JOIN land_spawns s ON s.land_id=l.id
                        LEFT JOIN rentals r ON r.land_id=l.id AND r.status='ACTIVE'
                        LEFT JOIN ownerships o ON o.land_id=l.id AND o.status='ACTIVE'
                        """);
                     ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        Land land = readLandFull(rs);
                        String id = land.id().toLowerCase(Locale.ROOT);
                        lands.put(id, land);
                        String t = rs.getString("tenant_uuid");
                        String o = rs.getString("owner_uuid");
                        if (t != null) {
                            holders.put(id, UUID.fromString(t));
                            long expMs = rs.getLong("rental_expires_at");
                            if (!rs.wasNull() && expMs > 0) {
                                expiries.put(id, Instant.ofEpochMilli(expMs));
                            }
                        } else if (o != null) {
                            holders.put(id, UUID.fromString(o));
                        }
                    }
                }
                try (PreparedStatement gStmt = connection.prepareStatement("SELECT * FROM land_geometry");
                     ResultSet grs = gStmt.executeQuery()) {
                    while (grs.next()) {
                        String id = grs.getString("land_id").toLowerCase(Locale.ROOT);
                        String worldName = grs.getString("world_name");
                        int minY = grs.getInt("min_y");
                        int maxY = grs.getInt("max_y");
                        if ("POLYGON".equalsIgnoreCase(grs.getString("geometry_type"))) {
                            List<PolygonGeometry.Point> pts = new ArrayList<>();
                            try (PreparedStatement pStmt = connection.prepareStatement(
                                    "SELECT x,z FROM land_geometry_points WHERE land_id=? ORDER BY point_index ASC")) {
                                pStmt.setString(1, id);
                                try (ResultSet prs = pStmt.executeQuery()) {
                                    while (prs.next()) pts.add(new PolygonGeometry.Point(prs.getInt("x"), prs.getInt("z")));
                                }
                            }
                            if (pts.size() >= 3) {
                                geometries.put(id, new PolygonGeometry(worldName, minY, maxY, pts));
                            }
                        } else {
                            geometries.put(id, new RectangleGeometry(worldName,
                                    grs.getInt("min_x"), grs.getInt("max_x"),
                                    minY, maxY, grs.getInt("min_z"), grs.getInt("max_z")));
                        }
                    }
                }
                try (PreparedStatement mStmt = connection.prepareStatement("SELECT * FROM land_members");
                     ResultSet mrs = mStmt.executeQuery()) {
                    while (mrs.next()) {
                        String id = mrs.getString("land_id").toLowerCase(Locale.ROOT);
                        UUID uid = UUID.fromString(mrs.getString("player_uuid"));
                        LandRole role = parseRole(mrs.getString("role"));
                        members.computeIfAbsent(id, ignored -> new ConcurrentHashMap<>()).put(uid, role);
                        memberships.computeIfAbsent(uid, ignored -> ConcurrentHashMap.newKeySet()).add(id);
                    }
                }
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
            landSnapshot.clear();
            landSnapshot.putAll(lands);
            activeHolderCache.clear();
            activeHolderCache.putAll(holders);
            activeRentalExpiryCache.clear();
            activeRentalExpiryCache.putAll(expiries);
            memberRoleCache.clear();
            memberRoleCache.putAll(members);
            playerMembershipCache.clear();
            playerMembershipCache.putAll(memberships);
            spatialIndex.replaceAll(geometries);
            blockRulesService.loadCountersFromStorage(blockRulesRepository.loadAllCounters().join());
            blockRulesService.reloadSync();
            return null;
        });
    }

    public CompletableFuture<List<Transaction>> getRecentTransactions(int limit) {
        return transactionService.repository().listRecent(limit, null);
    }

    public CompletableFuture<Boolean> applyLandBlockRulePreset(String landId, String preset) {
        if (landId == null || landId.isBlank()
                || !landSnapshot.containsKey(landId.toLowerCase(Locale.ROOT))
                || !blockRulesService.hasPreset(preset)) {
            return CompletableFuture.completedFuture(false);
        }
        return blockRulesRepository.saveLandRules(landId.toLowerCase(Locale.ROOT), "preset: " + preset.trim() + "\n")
                .thenCompose(ignored -> blockRulesService.reload());
    }

    public CompletableFuture<Boolean> addLandBlockRuleForAllActions(String landId, String pattern) {
        if (landId == null || landId.isBlank()
                || !landSnapshot.containsKey(landId.toLowerCase(Locale.ROOT))
                || pattern == null || pattern.isBlank() || pattern.length() > 128
                || pattern.startsWith("!") || pattern.chars().anyMatch(Character::isISOControl)
                || blockRulesService.currentSnapshot() == null) {
            return CompletableFuture.completedFuture(false);
        }
        String normalizedLandId = landId.toLowerCase(Locale.ROOT);
        String normalizedPattern = pattern.trim();
        PatternParser.CompileResult compiled = blockRulesService.testPattern(normalizedPattern);
        if (!compiled.warnings().isEmpty() || compiled.positiveMask().isEmpty()
                || !compiled.conditionals().isEmpty()) {
            return CompletableFuture.completedFuture(false);
        }
        return blockRulesRepository.updateLandRules(normalizedLandId, existing -> {
            YamlConfiguration rules = new YamlConfiguration();
            existing.ifPresent(serialized -> {
                try {
                    rules.loadFromString(serialized);
                } catch (InvalidConfigurationException exception) {
                    throw new IllegalArgumentException("Stored land block rules are invalid", exception);
                }
            });
            for (BlockRuleAction action : List.of(BlockRuleAction.BREAK, BlockRuleAction.PLACE,
                    BlockRuleAction.INTERACT, BlockRuleAction.CONTAINER)) {
                String path = "restrict." + action.configKey();
                List<String> patterns = new ArrayList<>(rules.getStringList(path));
                if (!patterns.contains(normalizedPattern)) {
                    patterns.add(normalizedPattern);
                }
                rules.set(path, patterns);
            }
            return rules.saveToString();
        }).thenCompose(ignored -> blockRulesService.reload());
    }

    public void setRegionSyncPort(RegionSyncPort regionSyncPort) {
        this.regionSyncPort = regionSyncPort == null ? RegionSyncPort.NOOP : regionSyncPort;
    }

    public RegionSyncPort regionSyncPort() {
        return regionSyncPort;
    }

    public CompletableFuture<Boolean> removeLandBlockRulePattern(String landId, String pattern) {
        if (landId == null || landId.isBlank() || pattern == null || pattern.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        String normalizedLandId = landId.toLowerCase(Locale.ROOT);
        String target = pattern.trim();
        return blockRulesRepository.updateLandRules(normalizedLandId, existing -> {
            YamlConfiguration rules = new YamlConfiguration();
            existing.ifPresent(serialized -> {
                try {
                    rules.loadFromString(serialized);
                } catch (InvalidConfigurationException exception) {
                    throw new IllegalArgumentException("Stored land block rules are invalid", exception);
                }
            });
            for (BlockRuleAction action : BlockRuleAction.values()) {
                String restrictPath = "restrict." + action.configKey();
                if (rules.contains(restrictPath)) {
                    List<String> list = new ArrayList<>(rules.getStringList(restrictPath));
                    list.removeIf(s -> s.equalsIgnoreCase(target));
                    rules.set(restrictPath, list.isEmpty() ? null : list);
                }
                String actionListPath = action.configKey() + ".list";
                if (rules.contains(actionListPath)) {
                    List<String> list = new ArrayList<>(rules.getStringList(actionListPath));
                    list.removeIf(s -> s.equalsIgnoreCase(target));
                    rules.set(actionListPath, list);
                }
            }
            return rules.saveToString();
        }).thenCompose(ignored -> blockRulesService.reload());
    }

    public CompletableFuture<Boolean> removeLandBlockRulePatternForAdmin(Player actor, String landId, String pattern) {
        return Sync.main(plugin, () -> actor != null && actor.isOnline()
                        && actor.hasPermission("valorialand.admin.blockrules"))
                .thenCompose(allowed -> allowed
                        ? removeLandBlockRulePattern(landId, pattern)
                        : CompletableFuture.completedFuture(false));
    }

    /** Loads land rules asynchronously for GUI rendering; callers render only after this future completes. */
    public CompletableFuture<List<String>> getLandBlockRulePatterns(String landId) {
        if (landId == null || landId.isBlank()) return CompletableFuture.completedFuture(List.of());
        return blockRulesRepository.loadLandRules(landId.toLowerCase(Locale.ROOT)).thenApply(raw -> {
            if (raw.isEmpty() || raw.get().isBlank()) return List.of();
            try {
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.loadFromString(raw.get());
                LinkedHashSet<String> patterns = new LinkedHashSet<>();
                var restrictions = yaml.getConfigurationSection("restrict");
                if (restrictions != null) {
                    for (String action : restrictions.getKeys(false)) {
                        patterns.addAll(restrictions.getStringList(action));
                    }
                }
                for (BlockRuleAction action : BlockRuleAction.values()) {
                    patterns.addAll(yaml.getStringList(action.configKey() + ".list"));
                }
                return List.copyOf(patterns);
            } catch (InvalidConfigurationException exception) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not parse stored block rules for land " + landId, exception);
                return List.of();
            }
        });
    }

    public List<String> getCachedLandRestrictionPatterns(String landId) {
        if (landId == null) return List.of();
        BlockRulesService.Snapshot snap = blockRulesService.currentSnapshot();
        if (snap == null) return List.of();
        String norm = landId.toLowerCase(Locale.ROOT);
        List<String> patterns = new ArrayList<>();
        try {
            Optional<String> raw = blockRulesRepository.loadLandRules(norm).getNow(Optional.empty());
            if (raw.isPresent() && !raw.get().isBlank()) {
                YamlConfiguration yml = new YamlConfiguration();
                yml.loadFromString(raw.get());
                var restrict = yml.getConfigurationSection("restrict");
                if (restrict != null) {
                    for (String key : restrict.getKeys(false)) {
                        for (String p : restrict.getStringList(key)) {
                            if (!patterns.contains(p)) patterns.add(p);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return List.copyOf(patterns);
    }

    public void refreshLandCache(String landId) {
        warmUpCaches();
        landRepository.invalidate(landId);
    }

    public EconomyService economyService() { return economy; }
    public LimitService limitService() { return limitService; }
    public SpatialIndex spatialIndex() { return spatialIndex; }
    public BlockKeyRegistry blockKeyRegistry() { return blockKeyRegistry; }
    public ProviderRegistry providerRegistry() { return providerRegistry; }
    public BlockRulesService blockRulesService() { return blockRulesService; }
    public RolePermissionService rolePermissionService() { return rolePermissionService; }
    public TransactionService transactionService() { return transactionService; }
    public TransferService transferService() { return transferService; }
    public LandRepository landRepository() { return landRepository; }
    public BlockRulesRepository blockRulesRepository() { return blockRulesRepository; }
    public PlayerPreferenceRepository preferenceRepository() { return preferenceRepository; }
    public NameCacheRepository nameCacheRepository() { return nameCacheRepository; }
    public DiscordWebhookService discordWebhookService() { return discordWebhookService; }

    public Collection<Land> cachedLands() {
        return List.copyOf(landSnapshot.values());
    }

    public Optional<Land> getCachedLand(String landId) {
        if (landId == null) return Optional.empty();
        return Optional.ofNullable(landSnapshot.get(landId.toLowerCase(Locale.ROOT)));
    }

    public Optional<UUID> getCachedHolder(String landId) {
        if (landId == null) return Optional.empty();
        return Optional.ofNullable(activeHolderCache.get(landId.toLowerCase(Locale.ROOT)));
    }

    public Optional<Instant> getCachedRentalExpiry(String landId) {
        if (landId == null) return Optional.empty();
        return Optional.ofNullable(activeRentalExpiryCache.get(landId.toLowerCase(Locale.ROOT)));
    }

    public Optional<Instant> getCachedPlayerNextExpiry(UUID playerId) {
        if (playerId == null) return Optional.empty();
        Instant earliest = null;
        for (Map.Entry<String, UUID> entry : activeHolderCache.entrySet()) {
            if (!playerId.equals(entry.getValue())) continue;
            Instant exp = activeRentalExpiryCache.get(entry.getKey());
            if (exp != null && (earliest == null || exp.isBefore(earliest))) {
                earliest = exp;
            }
        }
        return Optional.ofNullable(earliest);
    }

    public int getCachedPlayerMembershipsCount(UUID playerId) {
        if (playerId == null) return 0;
        Set<String> lands = playerMembershipCache.get(playerId);
        return lands == null ? 0 : lands.size();
    }

    public List<LandMember> getCachedMembers(String landId) {
        if (landId == null) return List.of();
        Map<UUID, LandRole> map = memberRoleCache.get(landId.toLowerCase(Locale.ROOT));
        if (map == null || map.isEmpty()) return List.of();
        return map.entrySet().stream()
                .map(e -> new LandMember(e.getKey(), e.getValue().name()))
                .sorted(Comparator.comparing(LandMember::role).thenComparing(m -> m.playerId().toString()))
                .toList();
    }

    public void cachePlayerTheme(UUID playerId, String theme) {
        if (playerId == null) return;
        if (theme == null || theme.isBlank()) playerThemeCache.remove(playerId);
        else playerThemeCache.put(playerId, theme.trim());
    }

    public Optional<String> getCachedTheme(UUID playerId) {
        return playerId == null ? Optional.empty() : Optional.ofNullable(playerThemeCache.get(playerId));
    }

    public CompletableFuture<Integer> countIncompleteOrReviewTransactions() {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement("""
                         SELECT COUNT(*) FROM transactions
                         WHERE status IN ('CREATED','PROCESSING','ECONOMY_COMPLETED','DATA_COMMITTED','REFUND_PENDING','MANUAL_REVIEW')
                         """);
                 ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            } catch (SQLException e) {
                return 0;
            }
        });
    }

    public CompletableFuture<LandActionResult> setAutoRenew(UUID player, String landId, boolean enabled) {
        String normId = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement stmt = connection.prepareStatement(
                         "UPDATE rentals SET auto_renew=? WHERE land_id=? AND tenant_uuid=? AND status='ACTIVE'")) {
                stmt.setBoolean(1, enabled);
                stmt.setString(2, normId);
                stmt.setString(3, player.toString());
                if (stmt.executeUpdate() == 0) {
                    return new LandActionResult(false, "land.not_owner");
                }
                return new LandActionResult(true, "command.autorenew_set");
            } catch (SQLException e) {
                plugin.getLogger().warning("Update auto-renew failed: " + e.getMessage());
                throw new CompletionException(e);
            }
        });
    }

    public LandRole resolveRole(UUID player, String landId) {
        String id = landId.toLowerCase(Locale.ROOT);
        UUID holder = activeHolderCache.get(id);
        Land land = landSnapshot.get(id);
        if (holder != null && holder.equals(player)) {
            return land != null && land.status() == LandStatus.OWNED ? LandRole.OWNER : LandRole.TENANT;
        }
        Map<UUID, LandRole> members = memberRoleCache.get(id);
        if (members != null && members.containsKey(player)) {
            return members.get(player);
        }
        return LandRole.VISITOR;
    }

    @Override public LandAPI getLandAPI() { return this; }
    @Override public RentalAPI getRentalAPI() { return this; }
    @Override public OwnershipAPI getOwnershipAPI() { return this; }
    @Override public TransferAPI getTransferAPI() { return this; }
    @Override public PermissionAPI getPermissionAPI() { return this; }
    @Override public EconomyAPI getEconomyAPI() { return this; }
    @Override public TransactionAPI getTransactionAPI() { return this; }
    @Override public LandTypeAPI getLandTypeAPI() { return this; }
    @Override public BlockRulesAPI getBlockRulesAPI() { return blockRulesService; }
    @Override public CustomContentAPI getCustomContentAPI() { return providerRegistry; }

    @Override
    public CompletableFuture<Optional<Land>> getLand(String landId) {
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT l.*,p.rental_price_minor,p.sale_price_minor,
                                s.world_name AS spawn_world, s.x AS spawn_x, s.y AS spawn_y,
                                s.z AS spawn_z, s.yaw AS spawn_yaw, s.pitch AS spawn_pitch
                         FROM lands l
                         LEFT JOIN land_pricing p ON p.land_id=l.id
                         LEFT JOIN land_spawns s ON s.land_id=l.id
                         WHERE LOWER(l.id)=?
                         """)) {
                statement.setString(1, landId.toLowerCase(Locale.ROOT));
                try (ResultSet rs = statement.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    Land land = readLandFull(rs);
                    landSnapshot.put(land.id().toLowerCase(Locale.ROOT), land);
                    return Optional.of(land);
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land lookup failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        });
    }

    /** Loads the persisted owner and member domain used to synchronize a land's WorldGuard region. */
    public CompletableFuture<Optional<RegionAccess>> getRegionAccess(String landId) {
        String normalized = landId.toLowerCase(Locale.ROOT);
        return getLand(normalized).thenCompose(land -> {
            if (land.isEmpty()) return CompletableFuture.completedFuture(Optional.empty());
            return database.supplyAsync(() -> {
                try (Connection connection = database.getConnection()) {
                    UUID holder = null;
                    try (PreparedStatement statement = connection.prepareStatement("""
                            SELECT r.tenant_uuid, o.owner_uuid
                            FROM land_active_contracts c
                            LEFT JOIN rentals r ON c.contract_type='RENTAL' AND r.id=c.contract_id
                            LEFT JOIN ownerships o ON c.contract_type='OWNERSHIP' AND o.id=c.contract_id
                            WHERE LOWER(c.land_id)=? AND c.state='ACTIVE'
                            """)) {
                        statement.setString(1, normalized);
                        try (ResultSet rs = statement.executeQuery()) {
                            if (rs.next()) {
                                String uuid = rs.getString("tenant_uuid");
                                if (uuid == null) uuid = rs.getString("owner_uuid");
                                if (uuid != null) holder = UUID.fromString(uuid);
                            }
                        }
                    }
                    Set<UUID> members = new HashSet<>();
                    try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT player_uuid FROM land_members WHERE LOWER(land_id)=?")) {
                        statement.setString(1, normalized);
                        try (ResultSet rs = statement.executeQuery()) {
                            while (rs.next()) members.add(UUID.fromString(rs.getString(1)));
                        }
                    }
                    return Optional.of(new RegionAccess(land.get(), holder, members));
                } catch (SQLException exception) {
                    throw new CompletionException(exception);
                }
            });
        });
    }

    /** Builds a recovery committer only when persisted transaction data is sufficient to replay safely. */
    public Optional<TransactionService.DomainCommitter> createRollForwardCommitter(Transaction tx) {
        if (tx == null || tx.landId() == null || tx.player() == null) return Optional.empty();
        String landId = tx.landId().toLowerCase(Locale.ROOT);
        try (Connection connection = database.getConnection()) {
            if ("RENT".equals(tx.type()) || "PURCHASE".equals(tx.type())) {
                String expectedContractType = "RENT".equals(tx.type()) ? "RENTAL" : "OWNERSHIP";
                String contractId;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT contract_type,contract_id FROM land_active_contracts WHERE tx_id=? AND state='RESERVED'")) {
                    statement.setString(1, tx.id().toString());
                    try (ResultSet rs = statement.executeQuery()) {
                        if (!rs.next() || !expectedContractType.equals(rs.getString("contract_type"))) return Optional.empty();
                        contractId = rs.getString("contract_id");
                    }
                }
                String persistedContractId = contractId;
                if ("RENT".equals(tx.type())) {
                    return Optional.of((c, txId) -> {
                        int durationDays;
                        double deposit;
                        try (PreparedStatement land = c.prepareStatement(
                                "SELECT status,rental_duration_days,rental_deposit FROM lands WHERE LOWER(id)=?")) {
                            land.setString(1, landId);
                            try (ResultSet rs = land.executeQuery()) {
                                if (!rs.next() || !"AVAILABLE".equals(rs.getString("status")))
                                    throw new SQLException("Land is no longer available for recovered rental");
                                durationDays = Math.max(1, rs.getInt("rental_duration_days"));
                                deposit = rs.getDouble("rental_deposit");
                            }
                        }
                        long startsAt = tx.createdAt().toEpochMilli();
                        try (PreparedStatement rental = c.prepareStatement("""
                                INSERT INTO rentals(id,land_id,tenant_uuid,starts_at,expires_at,price,deposit,status,total_paid_minor)
                                VALUES(?,?,?,?,?,?,?,'ACTIVE',?)
                                """)) {
                            rental.setString(1, persistedContractId);
                            rental.setString(2, landId);
                            rental.setString(3, tx.player().toString());
                            rental.setLong(4, startsAt);
                            rental.setLong(5, startsAt + durationDays * 86_400_000L);
                            rental.setDouble(6, tx.amount());
                            rental.setDouble(7, deposit);
                            rental.setLong(8, transactionMinorUnits(tx));
                            rental.executeUpdate();
                        }
                        try (PreparedStatement update = c.prepareStatement(
                                "UPDATE lands SET status='RENTED',lock_phase='NONE',updated_at=? WHERE LOWER(id)=?")) {
                            update.setLong(1, Instant.now().toEpochMilli());
                            update.setString(2, landId);
                            if (update.executeUpdate() != 1) throw new SQLException("Land disappeared during rental recovery");
                        }
                    });
                }
                return Optional.of((c, txId) -> {
                    try (PreparedStatement ownership = c.prepareStatement("""
                            INSERT INTO ownerships(id,land_id,owner_uuid,purchase_price,purchased_at,status)
                            VALUES(?,?,?,?,?,'ACTIVE')
                            """)) {
                        ownership.setString(1, persistedContractId);
                        ownership.setString(2, landId);
                        ownership.setString(3, tx.player().toString());
                        ownership.setDouble(4, tx.amount());
                        ownership.setLong(5, tx.createdAt().toEpochMilli());
                        ownership.executeUpdate();
                    }
                    try (PreparedStatement update = c.prepareStatement(
                            "UPDATE lands SET status='OWNED',lock_phase='NONE',updated_at=? WHERE LOWER(id)=? AND status='AVAILABLE'")) {
                        update.setLong(1, Instant.now().toEpochMilli());
                        update.setString(2, landId);
                        if (update.executeUpdate() != 1) throw new SQLException("Land is no longer available for recovered purchase");
                    }
                });
            }
            if ("RENEW".equals(tx.type())) {
                java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\+(\\d+)d(?:\\s|$)")
                        .matcher(tx.details() == null ? "" : tx.details());
                if (!matcher.find()) return Optional.empty();
                int addDays = Integer.parseInt(matcher.group(1));
                if (addDays < 1 || addDays > 3650) return Optional.empty();
                return Optional.of((c, txId) -> {
                    String rentalId;
                    long oldExpiry;
                    try (PreparedStatement rental = c.prepareStatement("""
                            SELECT id,expires_at FROM rentals WHERE LOWER(land_id)=? AND tenant_uuid=?
                            ORDER BY starts_at DESC LIMIT 1
                            """)) {
                        rental.setString(1, landId);
                        rental.setString(2, tx.player().toString());
                        try (ResultSet rs = rental.executeQuery()) {
                            if (!rs.next()) throw new SQLException("Rental missing during renewal recovery");
                            rentalId = rs.getString("id");
                            oldExpiry = rs.getLong("expires_at");
                        }
                    }
                    long newExpiry = Math.max(Instant.now().toEpochMilli(), oldExpiry) + addDays * 86_400_000L;
                    try (PreparedStatement update = c.prepareStatement("""
                            UPDATE rentals SET expires_at=?,status='ACTIVE',grace_ends_at=NULL,
                                total_paid_minor=total_paid_minor+? WHERE id=?
                            """)) {
                        update.setLong(1, newExpiry);
                        update.setLong(2, transactionMinorUnits(tx));
                        update.setString(3, rentalId);
                        update.executeUpdate();
                    }
                    try (PreparedStatement renewal = c.prepareStatement(
                            "INSERT INTO rental_renewals(id,rental_id,amount,duration_days,created_at) VALUES(?,?,?,?,?)")) {
                        renewal.setString(1, UUID.randomUUID().toString());
                        renewal.setString(2, rentalId);
                        renewal.setDouble(3, tx.amount());
                        renewal.setInt(4, addDays);
                        renewal.setLong(5, Instant.now().toEpochMilli());
                        renewal.executeUpdate();
                    }
                    try (PreparedStatement land = c.prepareStatement(
                            "UPDATE lands SET status='RENTED',lock_phase='NONE',updated_at=? WHERE LOWER(id)=?")) {
                        land.setLong(1, Instant.now().toEpochMilli());
                        land.setString(2, landId);
                        land.executeUpdate();
                    }
                    try (PreparedStatement delete = c.prepareStatement(
                            "DELETE FROM land_active_contracts WHERE LOWER(land_id)=?")) {
                        delete.setString(1, landId);
                        delete.executeUpdate();
                    }
                    try (PreparedStatement active = c.prepareStatement("""
                            INSERT INTO land_active_contracts(land_id,contract_type,contract_id,state,tx_id)
                            VALUES(?,'RENTAL',?,'ACTIVE',?)
                            """)) {
                        active.setString(1, landId);
                        active.setString(2, rentalId);
                        active.setString(3, txId.toString());
                        active.executeUpdate();
                    }
                });
            }
        } catch (SQLException | IllegalArgumentException exception) {
            plugin.getLogger().warning("Could not prepare transaction recovery for " + tx.id()
                    + ": " + exception.getMessage());
        }
        return Optional.empty();
    }

    private long transactionMinorUnits(Transaction tx) {
        return Money.of(BigDecimal.valueOf(tx.amount()).setScale(tx.currencyScale(), RoundingMode.HALF_UP),
                tx.currencyScale()).minorUnits();
    }

    @Override
    public CompletableFuture<List<Land>> getPlayerLands(UUID player) {
        return database.supplyAsync(() -> {
            List<Land> lands = new ArrayList<>();
            String sql = """
                    SELECT l.*,p.rental_price_minor,p.sale_price_minor,
                           s.world_name AS spawn_world, s.x AS spawn_x, s.y AS spawn_y,
                           s.z AS spawn_z, s.yaw AS spawn_yaw, s.pitch AS spawn_pitch
                    FROM lands l
                    LEFT JOIN land_pricing p ON p.land_id=l.id
                    LEFT JOIN land_spawns s ON s.land_id=l.id
                    LEFT JOIN rentals r ON r.land_id=l.id AND r.status='ACTIVE'
                    LEFT JOIN ownerships o ON o.land_id=l.id AND o.status='ACTIVE'
                    WHERE r.tenant_uuid=? OR o.owner_uuid=?
                    """;
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, player.toString());
                statement.setString(2, player.toString());
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) lands.add(readLandFull(rs));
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
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        return database.supplyAsync(() -> {
            List<Land> lands = new ArrayList<>();
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT l.*,p.rental_price_minor,p.sale_price_minor,
                                s.world_name AS spawn_world, s.x AS spawn_x, s.y AS spawn_y,
                                s.z AS spawn_z, s.yaw AS spawn_yaw, s.pitch AS spawn_pitch
                         FROM lands l
                         LEFT JOIN land_pricing p ON p.land_id=l.id
                         LEFT JOIN land_spawns s ON s.land_id=l.id
                         ORDER BY l.id LIMIT ? OFFSET ?
                         """)) {
                statement.setInt(1, safeSize);
                statement.setInt(2, (safePage - 1) * safeSize);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) lands.add(readLandFull(rs));
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Land list failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
            return lands;
        });
    }

    private Land readLandFull(ResultSet rs) throws SQLException {
        UUID worldId = rs.getString("world_id") == null ? null : UUID.fromString(rs.getString("world_id"));
        long rentalMinor = rs.getLong("rental_price_minor");
        Money rentalOverride = rs.wasNull() ? null : Money.ofMinorUnits(rentalMinor);
        long saleMinor = rs.getLong("sale_price_minor");
        Money saleOverride = rs.wasNull() ? null : Money.ofMinorUnits(saleMinor);
        PricingService.Price effectivePrice = resolvePrice(
                rs.getString("id"), rentalOverride, saleOverride, rs.getString("type"));
        String lp = rs.getString("lock_phase");
        LockPhase lockPhase = lp == null || lp.isBlank() ? LockPhase.NONE : LockPhase.valueOf(lp);
        String prev = rs.getString("previous_status");
        LandStatus prevStatus = prev == null || prev.isBlank() ? null : LandStatus.valueOf(prev);
        String sw = rs.getString("spawn_world");
        Optional<Location3D> spawn = sw == null ? Optional.empty()
                : Optional.of(new Location3D(sw, rs.getDouble("spawn_x"), rs.getDouble("spawn_y"),
                rs.getDouble("spawn_z"), rs.getFloat("spawn_yaw"), rs.getFloat("spawn_pitch")));
        String cb = rs.getString("created_by");
        return new Land(
                rs.getString("id"), configManager.landName(rs.getString("id"), rs.getString("name")),
                rs.getString("type"), LandStatus.valueOf(rs.getString("status")), lockPhase, prevStatus,
                worldId, rs.getString("world_name"), rs.getLong("area"),
                rs.getInt("min_y"), rs.getInt("max_y"),
                new LandPricing(effectivePrice.rental(), effectivePrice.sale()),
                spawn, cb == null || cb.isBlank() ? null : UUID.fromString(cb),
                Instant.ofEpochMilli(rs.getLong("created_at")),
                Instant.ofEpochMilli(rs.getLong("updated_at")),
                rs.getBoolean("enabled"));
    }

    public void reloadEconomy() { economy.reload(); }

    public void reloadPricing() {
        pricing = new PricingService(configManager.globalRentalPrice(), configManager.globalSalePrice());
    }

    private PricingService.Price resolvePrice(
            String landId, Money rentalOverride, Money saleOverride, String landType) {
        return pricing.resolve(landId, rentalOverride, saleOverride,
                configManager.typeRentalPrice(landType), configManager.typeSalePrice(landType));
    }

    public String formatAmount(double amount) { return economy.format(amount); }

    @Override
    public CompletableFuture<RentalResult> rent(UUID player, String landId) {
        if (!transactionService.checkRateLimit(player)) {
            return CompletableFuture.completedFuture(new RentalResult(false, "general.rate_limited", null));
        }
        String normId = landId.toLowerCase(Locale.ROOT);
        return getLand(normId).thenCompose(opt -> {
            if (opt.isEmpty()) return CompletableFuture.completedFuture(new RentalResult(false, "general.unknown_land", null));
            Land land = opt.get();
            if (land.status() != LandStatus.AVAILABLE) {
                return CompletableFuture.completedFuture(new RentalResult(false, "rental.already_active", null));
            }
            return checkPreEventAndLimits(player, land, true).thenCompose(checkMsg -> {
                if (checkMsg != null) {
                    return CompletableFuture.completedFuture(new RentalResult(false, checkMsg, null));
                }
                int scale = configManager.currencyScale();
                Money rentalPrice = land.pricing().rentalOverride() != null
                        ? land.pricing().rentalOverride()
                        : Money.of(BigDecimal.valueOf(land.rentalPrice()).setScale(scale, RoundingMode.HALF_UP), scale);
                UUID rentalId = UUID.randomUUID();
                int defaultDays = Math.max(1, configManager.settings("rental").getInt("duration.default-days", 30));
                Instant now = Instant.now();
                Instant expiresAt = now.plusSeconds(defaultDays * 86400L);
                Rental planned = new Rental(rentalId, normId, player, now, expiresAt,
                        rentalPrice.toBigDecimal(scale).doubleValue(), 0.0, RentalStatus.ACTIVE);

                return transactionService.executeCharge(
                        player, normId, "RENTAL", rentalId.toString(), "RENT", rentalPrice,
                        "rent:" + normId + ":" + player + ":" + (now.toEpochMilli() / 1000L),
                        "Rent " + normId, true,
                        (connection, txId) -> {
                            try (PreparedStatement sel = connection.prepareStatement(
                                    "SELECT status, rental_duration_days, rental_deposit FROM lands WHERE LOWER(id)=?")) {
                                sel.setString(1, normId);
                                try (ResultSet rs = sel.executeQuery()) {
                                    if (!rs.next() || !"AVAILABLE".equals(rs.getString("status"))) {
                                        throw new SQLException("Land no longer available");
                                    }
                                    int d = Math.max(1, rs.getInt("rental_duration_days"));
                                    double dep = rs.getDouble("rental_deposit");
                                    long expMs = now.plusSeconds(d * 86400L).toEpochMilli();
                                    try (PreparedStatement ins = connection.prepareStatement("""
                                            INSERT INTO rentals(id,land_id,tenant_uuid,starts_at,expires_at,price,deposit,
                                                status,total_paid_minor)
                                            VALUES(?,?,?,?,?,?,?,'ACTIVE',?)
                                            """)) {
                                        ins.setString(1, rentalId.toString());
                                        ins.setString(2, normId);
                                        ins.setString(3, player.toString());
                                        ins.setLong(4, now.toEpochMilli());
                                        ins.setLong(5, expMs);
                                        ins.setDouble(6, planned.price());
                                        ins.setDouble(7, dep);
                                        ins.setLong(8, rentalPrice.minorUnits());
                                        ins.executeUpdate();
                                    }
                                }
                            }
                            try (PreparedStatement upd = connection.prepareStatement(
                                    "UPDATE lands SET status='RENTED', lock_phase='NONE', updated_at=? WHERE LOWER(id)=?")) {
                                upd.setLong(1, Instant.now().toEpochMilli());
                                upd.setString(2, normId);
                                upd.executeUpdate();
                            }
                            activeHolderCache.put(normId, player);
                        },
                        tx -> {
                            refreshLandCache(normId);
                            regionSyncPort.syncLand(normId);
                            Player online = Bukkit.getPlayer(player);
                            if (online != null && Bukkit.isPrimaryThread()) {
                                Bukkit.getPluginManager().callEvent(new LandRentEvent(online, normId));
                            }
                        }
                ).thenApply(exec -> exec.success()
                        ? new RentalResult(true, "rental.success", planned)
                        : new RentalResult(false, exec.messageKey(), null));
            });
        });
    }

    @Override
    public CompletableFuture<RentalResult> renew(UUID player, String landId, int days) {
        String normId = landId.toLowerCase(Locale.ROOT);
        return getRental(normId).thenCompose(optional -> {
            if (optional.isEmpty() || !optional.get().tenant().equals(player)
                    || (optional.get().status() != RentalStatus.ACTIVE
                    && optional.get().status() != RentalStatus.EXPIRED)) {
                return CompletableFuture.completedFuture(new RentalResult(false, "rental.expired", null));
            }
            Rental rental = optional.get();
            // Check if land is in LOCKED (non-grace) state
            Land cached = landSnapshot.get(normId);
            if (cached != null && cached.status() == LandStatus.EXPIRED_LOCKED
                    && cached.lockPhase() == LockPhase.LOCKED) {
                return CompletableFuture.completedFuture(new RentalResult(false, "rental.expired", null));
            }
            int addDays = Math.max(1, days);
            long baseMillis = Math.max(Instant.now().toEpochMilli(), rental.expiresAt().toEpochMilli());
            long newExpiryMillis = baseMillis + addDays * 86400_000L;
            long maxTotalMillis = Instant.now().toEpochMilli() + configManager.maxTotalRentalDays() * 86400_000L;
            if (newExpiryMillis > maxTotalMillis) {
                return CompletableFuture.completedFuture(new RentalResult(false, "rental.max_total_days", null));
            }

            int scale = configManager.currencyScale();
            Money price = Money.of(BigDecimal.valueOf(rental.price()).setScale(scale, RoundingMode.HALF_UP), scale);
            return firePreRenew(player, normId, addDays).thenCompose(allowed -> {
                if (!allowed) {
                    return CompletableFuture.completedFuture(new RentalResult(false, "general.no_permission", null));
                }
                return transactionService.executeCharge(
                        player, normId, "RENTAL", rental.id().toString(), "RENEW", price,
                        "renew:" + UUID.randomUUID(), "Renew " + normId + " +" + addDays + "d", false,
                        (connection, txId) -> {
                            try (PreparedStatement upd = connection.prepareStatement(
                                    "UPDATE rentals SET expires_at=?, status='ACTIVE', grace_ends_at=NULL, "
                                            + "total_paid_minor = total_paid_minor + ? WHERE id=?")) {
                                upd.setLong(1, newExpiryMillis);
                                upd.setLong(2, price.minorUnits());
                                upd.setString(3, rental.id().toString());
                                upd.executeUpdate();
                            }
                            try (PreparedStatement log = connection.prepareStatement(
                                    "INSERT INTO rental_renewals(id,rental_id,amount,duration_days,created_at) VALUES(?,?,?,?,?)")) {
                                log.setString(1, UUID.randomUUID().toString());
                                log.setString(2, rental.id().toString());
                                log.setDouble(3, rental.price());
                                log.setInt(4, addDays);
                                log.setLong(5, Instant.now().toEpochMilli());
                                log.executeUpdate();
                            }
                            // Restore GRACE -> RENTED if applicable
                            try (PreparedStatement updLand = connection.prepareStatement(
                                    "UPDATE lands SET status='RENTED', lock_phase='NONE', updated_at=? WHERE LOWER(id)=?")) {
                                updLand.setLong(1, Instant.now().toEpochMilli());
                                updLand.setString(2, normId);
                                updLand.executeUpdate();
                            }
                            // Ensure active contract exists
                            try (PreparedStatement delC = connection.prepareStatement(
                                    "DELETE FROM land_active_contracts WHERE land_id=?");
                                 PreparedStatement insC = connection.prepareStatement(
                                         "INSERT INTO land_active_contracts(land_id,contract_type,contract_id,state,tx_id) "
                                                 + "VALUES(?,'RENTAL',?,'ACTIVE',?)")) {
                                delC.setString(1, normId);
                                delC.executeUpdate();
                                insC.setString(1, normId);
                                insC.setString(2, rental.id().toString());
                                insC.setString(3, txId.toString());
                                insC.executeUpdate();
                            }
                        },
                        tx -> {
                            refreshLandCache(normId);
                            regionSyncPort.syncLand(normId);
                            if (Bukkit.isPrimaryThread()) {
                                Bukkit.getPluginManager().callEvent(new LandRenewEvent(player, normId, addDays));
                            }
                        }
                ).thenApply(exec -> exec.success()
                        ? new RentalResult(true, "rental.renewed",
                        new Rental(rental.id(), normId, player, rental.startsAt(),
                                Instant.ofEpochMilli(newExpiryMillis), rental.price(), rental.deposit(), RentalStatus.ACTIVE))
                        : new RentalResult(false, exec.messageKey(), null));
            });
        });
    }

    @Override
    public CompletableFuture<Optional<Rental>> getRental(String landId) {
        String normId = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT * FROM rentals WHERE land_id=? ORDER BY starts_at DESC LIMIT 1")) {
                statement.setString(1, normId);
                try (ResultSet rs = statement.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(new Rental(UUID.fromString(rs.getString("id")), normId,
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
        if (!transactionService.checkRateLimit(player)) {
            return CompletableFuture.completedFuture(new OwnershipResult(false, "general.rate_limited", null));
        }
        String normId = landId.toLowerCase(Locale.ROOT);
        return getLand(normId).thenCompose(opt -> {
            if (opt.isEmpty()) return CompletableFuture.completedFuture(new OwnershipResult(false, "general.unknown_land", null));
            Land land = opt.get();
            if (land.status() != LandStatus.AVAILABLE) {
                return CompletableFuture.completedFuture(new OwnershipResult(false, "ownership.already_owned", null));
            }
            return checkPreEventAndLimits(player, land, false).thenCompose(checkMsg -> {
                if (checkMsg != null) {
                    return CompletableFuture.completedFuture(new OwnershipResult(false, checkMsg, null));
                }
                int scale = configManager.currencyScale();
                Money salePrice = land.pricing().saleOverride() != null
                        ? land.pricing().saleOverride()
                        : Money.of(BigDecimal.valueOf(land.salePrice()).setScale(scale, RoundingMode.HALF_UP), scale);
                UUID ownershipId = UUID.randomUUID();
                Instant now = Instant.now();
                Ownership planned = new Ownership(ownershipId, normId, player,
                        salePrice.toBigDecimal(scale).doubleValue(), now, OwnershipStatus.ACTIVE);

                return transactionService.executeCharge(
                        player, normId, "OWNERSHIP", ownershipId.toString(), "PURCHASE", salePrice,
                        "purchase:" + normId + ":" + player + ":" + (now.toEpochMilli() / 1000L),
                        "Purchase " + normId, true,
                        (connection, txId) -> {
                            try (PreparedStatement sel = connection.prepareStatement(
                                    "SELECT status FROM lands WHERE LOWER(id)=?")) {
                                sel.setString(1, normId);
                                try (ResultSet rs = sel.executeQuery()) {
                                    if (!rs.next() || !"AVAILABLE".equals(rs.getString("status"))) {
                                        throw new SQLException("Land no longer available");
                                    }
                                }
                            }
                            try (PreparedStatement ins = connection.prepareStatement("""
                                    INSERT INTO ownerships(id,land_id,owner_uuid,purchase_price,purchased_at,status)
                                    VALUES(?,?,?,?,?,'ACTIVE')
                                    """)) {
                                ins.setString(1, ownershipId.toString());
                                ins.setString(2, normId);
                                ins.setString(3, player.toString());
                                ins.setDouble(4, planned.purchasePrice());
                                ins.setLong(5, now.toEpochMilli());
                                ins.executeUpdate();
                            }
                            try (PreparedStatement upd = connection.prepareStatement(
                                    "UPDATE lands SET status='OWNED', lock_phase='NONE', updated_at=? WHERE LOWER(id)=?")) {
                                upd.setLong(1, Instant.now().toEpochMilli());
                                upd.setString(2, normId);
                                upd.executeUpdate();
                            }
                            activeHolderCache.put(normId, player);
                        },
                        tx -> {
                            refreshLandCache(normId);
                            regionSyncPort.syncLand(normId);
                            if (Bukkit.isPrimaryThread()) {
                                Bukkit.getPluginManager().callEvent(new LandPurchaseEvent(player, normId));
                            }
                        }
                ).thenApply(exec -> exec.success()
                        ? new OwnershipResult(true, "ownership.success", planned)
                        : new OwnershipResult(false, exec.messageKey(), null));
            });
        });
    }

    @Override
    public CompletableFuture<Optional<Ownership>> getOwnership(String landId) {
        String normId = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT * FROM ownerships WHERE land_id=? ORDER BY purchased_at DESC LIMIT 1")) {
                statement.setString(1, normId);
                try (ResultSet rs = statement.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(new Ownership(UUID.fromString(rs.getString("id")), normId,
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
        String normId = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    String contractType;
                    String contractId;
                    try (PreparedStatement statement = connection.prepareStatement(
                            "SELECT contract_type,contract_id FROM land_active_contracts WHERE land_id=?")) {
                        statement.setString(1, normId);
                        try (ResultSet rs = statement.executeQuery()) {
                            if (!rs.next()) return new LandActionResult(false, "general.unknown_land");
                            contractType = rs.getString("contract_type");
                            contractId = rs.getString("contract_id");
                        }
                    }

                    double refundAmount = 0.0;
                    if ("RENTAL".equals(contractType)) {
                        try (PreparedStatement sel = connection.prepareStatement(
                                "SELECT starts_at, expires_at, price, deposit FROM rentals WHERE id=? AND tenant_uuid=? AND status='ACTIVE'")) {
                            sel.setString(1, contractId);
                            sel.setString(2, player.toString());
                            try (ResultSet rs = sel.executeQuery()) {
                                if (!rs.next()) {
                                    connection.rollback();
                                    return new LandActionResult(false, "land.not_owner");
                                }
                                long startsAt = rs.getLong("starts_at");
                                long expiresAt = rs.getLong("expires_at");
                                double price = rs.getDouble("price");
                                double deposit = rs.getDouble("deposit");
                                refundAmount = computeAbandonRefund(startsAt, expiresAt, price, deposit);
                            }
                        }
                        try (PreparedStatement upd = connection.prepareStatement(
                                "UPDATE rentals SET status='RETURNED' WHERE id=?")) {
                            upd.setString(1, contractId);
                            upd.executeUpdate();
                        }
                    } else {
                        try (PreparedStatement update = connection.prepareStatement(
                                "UPDATE ownerships SET status='CANCELLED' WHERE id=? AND owner_uuid=? AND status='ACTIVE'")) {
                            update.setString(1, contractId);
                            update.setString(2, player.toString());
                            if (update.executeUpdate() != 1) {
                                connection.rollback();
                                return new LandActionResult(false, "land.not_owner");
                            }
                        }
                    }

                    try (PreparedStatement delete = connection.prepareStatement(
                            "DELETE FROM land_active_contracts WHERE land_id=?");
                         PreparedStatement updateLand = connection.prepareStatement(
                                 "UPDATE lands SET status='AVAILABLE', lock_phase='NONE', updated_at=? WHERE LOWER(id)=?");
                         PreparedStatement deleteMembers = connection.prepareStatement(
                                 "DELETE FROM land_members WHERE land_id=?")) {
                        delete.setString(1, normId);
                        delete.executeUpdate();
                        updateLand.setLong(1, Instant.now().toEpochMilli());
                        updateLand.setString(2, normId);
                        updateLand.executeUpdate();
                        deleteMembers.setString(1, normId);
                        deleteMembers.executeUpdate();
                    }
                    connection.commit();
                    activeHolderCache.remove(normId);
                    activeRentalExpiryCache.remove(normId);
                    Map<UUID, LandRole> oldMembers = memberRoleCache.remove(normId);
                    if (oldMembers != null) {
                        oldMembers.keySet().forEach(uid -> {
                            Set<String> set = playerMembershipCache.get(uid);
                            if (set != null) set.remove(normId);
                        });
                    }
                    return new LandActionResult(true, refundAmount > 0 ? "REFUND:" + refundAmount : "land.abandon_success");
                } catch (SQLException exception) {
                    connection.rollback();
                    throw exception;
                }
            } catch (SQLException exception) {
                plugin.getLogger().warning("Abandon land failed: " + exception.getMessage());
                throw new CompletionException(exception);
            }
        }).thenCompose(res -> {
            if (!res.success()) return CompletableFuture.completedFuture(res);
            refreshLandCache(normId);
            regionSyncPort.syncLand(normId);
            if (res.messageKey().startsWith("REFUND:")) {
                double amt = Double.parseDouble(res.messageKey().substring("REFUND:".length()));
                int scale = configManager.currencyScale();
                Money refundMoney = Money.of(BigDecimal.valueOf(amt).setScale(scale, RoundingMode.HALF_UP), scale);
                return transactionService.executeRefund(player, normId, "ABANDON_REFUND", refundMoney,
                                "abandon-refund:" + UUID.randomUUID(), "Abandon refund " + normId)
                        .thenApply(exec -> new LandActionResult(true,
                                exec.success() ? "land.abandon_refund" : "land.abandon_success"));
            }
            return CompletableFuture.completedFuture(res);
        });
    }

    public CompletableFuture<LandActionResult> sellToSystem(UUID owner, String landId) {
        if (!configManager.resaleEnabled()) {
            return CompletableFuture.completedFuture(new LandActionResult(false, "ownership.resale_disabled"));
        }
        String normId = landId.toLowerCase(Locale.ROOT);
        return getOwnership(normId).thenCompose(opt -> {
            if (opt.isEmpty() || !opt.get().owner().equals(owner) || opt.get().status() != OwnershipStatus.ACTIVE) {
                return CompletableFuture.completedFuture(new LandActionResult(false, "land.not_owner"));
            }
            Ownership ownership = opt.get();
            int scale = configManager.currencyScale();
            BigDecimal resaleAmt = BigDecimal.valueOf(ownership.purchasePrice())
                    .multiply(BigDecimal.valueOf(configManager.resalePercent()))
                    .divide(BigDecimal.valueOf(100), scale, RoundingMode.HALF_UP);
            Money payout = Money.of(resaleAmt, scale);
            return database.supplyAsync(() -> {
                try (Connection connection = database.getConnection()) {
                    connection.setAutoCommit(false);
                    try (PreparedStatement updOwn = connection.prepareStatement(
                            "UPDATE ownerships SET status='SOLD' WHERE id=? AND status='ACTIVE'");
                         PreparedStatement delC = connection.prepareStatement(
                                 "DELETE FROM land_active_contracts WHERE land_id=?");
                         PreparedStatement delM = connection.prepareStatement(
                                 "DELETE FROM land_members WHERE land_id=?");
                         PreparedStatement updLand = connection.prepareStatement(
                                 "UPDATE lands SET status='AVAILABLE', lock_phase='NONE', updated_at=? WHERE LOWER(id)=?")) {
                        updOwn.setString(1, ownership.id().toString());
                        if (updOwn.executeUpdate() != 1) {
                            connection.rollback();
                            return false;
                        }
                        delC.setString(1, normId);
                        delC.executeUpdate();
                        delM.setString(1, normId);
                        delM.executeUpdate();
                        updLand.setLong(1, Instant.now().toEpochMilli());
                        updLand.setString(2, normId);
                        updLand.executeUpdate();
                        connection.commit();
                        return true;
                    } catch (SQLException e) {
                        connection.rollback();
                        throw e;
                    }
                } catch (SQLException e) {
                    throw new CompletionException(e);
                }
            }).thenCompose(ok -> {
                if (!ok) return CompletableFuture.completedFuture(new LandActionResult(false, "land.not_owner"));
                refreshLandCache(normId);
                regionSyncPort.syncLand(normId);
                return transactionService.executeRefund(owner, normId, "RESALE", payout,
                                "resale:" + ownership.id(), "Resale " + normId)
                        .thenApply(exec -> new LandActionResult(exec.success(),
                                exec.success() ? "ownership.resale_success" : "economy.refund_failed"));
            });
        });
    }

    private double computeAbandonRefund(long startsAt, long expiresAt, double price, double deposit) {
        String mode = configManager.refundMode();
        String depMode = configManager.depositRefundMode();
        double refund = 0.0;
        long now = Instant.now().toEpochMilli();
        if ("PRORATED".equals(mode) && expiresAt > now && expiresAt > startsAt) {
            double ratio = (double) (expiresAt - now) / (double) (expiresAt - startsAt);
            refund += Math.max(0.0, price * ratio);
        }
        if ("FULL_DEPOSIT_ONLY".equals(mode) || "ALWAYS".equals(depMode) || "IF_NO_DAMAGE".equals(depMode)) {
            if (!"NEVER".equals(depMode)) refund += Math.max(0.0, deposit);
        }
        return refund;
    }

    public CompletableFuture<LandMembersResult> getLandMembers(UUID actor, String landId) {
        String normId = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                if (!canManageLand(connection, actor, normId)) {
                    return new LandMembersResult(false, List.of());
                }
                List<LandMember> members = new ArrayList<>();
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT player_uuid,role FROM land_members WHERE land_id=? ORDER BY role,player_uuid")) {
                    statement.setString(1, normId);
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
        String normId = landId.toLowerCase(Locale.ROOT);
        if (actor.equals(member)) return CompletableFuture.completedFuture(new LandActionResult(false, "members.cannot_self"));
        return firePrePermChange(actor, member, normId, role).thenCompose(allowed -> {
            if (!allowed) return CompletableFuture.completedFuture(new LandActionResult(false, "general.no_permission"));
            return database.supplyAsync(() -> {
                try (Connection connection = database.getConnection()) {
                    connection.setAutoCommit(false);
                    try {
                        if (!canManageLand(connection, actor, normId)) {
                            connection.rollback();
                            return new LandActionResult(false, "land.not_owner");
                        }
                        int updated;
                        try (PreparedStatement statement = connection.prepareStatement(
                                "UPDATE land_members SET role=? WHERE land_id=? AND player_uuid=?")) {
                            statement.setString(1, role);
                            statement.setString(2, normId);
                            statement.setString(3, member.toString());
                            updated = statement.executeUpdate();
                        }
                        if (updated == 0) {
                            try (PreparedStatement statement = connection.prepareStatement(
                                    "INSERT INTO land_members(land_id,player_uuid,role) VALUES(?,?,?)")) {
                                statement.setString(1, normId);
                                statement.setString(2, member.toString());
                                statement.setString(3, role);
                                statement.executeUpdate();
                            }
                        }
                        connection.commit();
                        memberRoleCache.computeIfAbsent(normId, ignored -> new ConcurrentHashMap<>())
                                .put(member, parseRole(role));
                        playerMembershipCache.computeIfAbsent(member, ignored -> ConcurrentHashMap.newKeySet())
                                .add(normId);
                        regionSyncPort.syncLand(normId);
                        Sync.main(plugin, () -> Bukkit.getPluginManager().callEvent(
                                new LandPermissionChangeEvent(actor, member, normId, role)));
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
        });
    }

    public CompletableFuture<LandActionResult> removeLandMember(UUID actor, UUID member, String landId) {
        String normId = landId.toLowerCase(Locale.ROOT);
        return firePrePermChange(actor, member, normId, "REMOVE").thenCompose(allowed -> {
            if (!allowed) return CompletableFuture.completedFuture(new LandActionResult(false, "general.no_permission"));
            return database.supplyAsync(() -> {
                try (Connection connection = database.getConnection()) {
                    if (!canManageLand(connection, actor, normId)) {
                        return new LandActionResult(false, "land.not_owner");
                    }
                    try (PreparedStatement statement = connection.prepareStatement(
                            "DELETE FROM land_members WHERE land_id=? AND player_uuid=?")) {
                        statement.setString(1, normId);
                        statement.setString(2, member.toString());
                        if (statement.executeUpdate() == 0) {
                            return new LandActionResult(false, "members.not_found");
                        }
                    }
                    Map<UUID, LandRole> map = memberRoleCache.get(normId);
                    if (map != null) map.remove(member);
                    Set<String> mset = playerMembershipCache.get(member);
                    if (mset != null) mset.remove(normId);
                    regionSyncPort.syncLand(normId);
                    Sync.main(plugin, () -> Bukkit.getPluginManager().callEvent(
                            new LandPermissionChangeEvent(actor, member, normId, "REMOVE")));
                    return new LandActionResult(true, "members.removed");
                } catch (SQLException exception) {
                    plugin.getLogger().warning("Remove land member failed: " + exception.getMessage());
                    throw new CompletionException(exception);
                }
            });
        });
    }

    public CompletableFuture<LandActionResult> updateLandMemberRole(
            UUID actor, UUID member, String landId, String role) {
        String normId = landId.toLowerCase(Locale.ROOT);
        return database.supplyAsync(() -> {
            try (Connection connection = database.getConnection()) {
                if (!canManageLand(connection, actor, normId)) {
                    return new LandActionResult(false, "land.not_owner");
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE land_members SET role=? WHERE land_id=? AND player_uuid=?")) {
                    statement.setString(1, role);
                    statement.setString(2, normId);
                    statement.setString(3, member.toString());
                    if (statement.executeUpdate() == 0) {
                        return new LandActionResult(false, "members.not_found");
                    }
                }
                memberRoleCache.computeIfAbsent(normId, ignored -> new ConcurrentHashMap<>())
                        .put(member, parseRole(role));
                playerMembershipCache.computeIfAbsent(member, ignored -> ConcurrentHashMap.newKeySet())
                        .add(normId);
                regionSyncPort.syncLand(normId);
                Sync.main(plugin, () -> Bukkit.getPluginManager().callEvent(
                        new LandPermissionChangeEvent(actor, member, normId, role)));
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
        return transferContractDirect(from, to, landId, "RENTAL");
    }

    @Override
    public CompletableFuture<TransferResult> transferOwnership(UUID from, UUID to, String landId) {
        return transferContractDirect(from, to, landId, "OWNERSHIP");
    }

    @Override
    public CompletableFuture<TransferResult> requestTransfer(UUID from, UUID to, String landId) {
        return Sync.main(plugin, () -> {
            Player recipient = Bukkit.getPlayer(to);
            Set<String> groups = extractLimitGroups(recipient);
            boolean bypass = recipient != null && recipient.hasPermission("valorialand.bypass.limits");
            return new Object[]{ groups, bypass };
        }).thenCompose(ctx -> transferService.requestTransfer(from, to, landId,
                (Set<String>) ctx[0], (Boolean) ctx[1]));
    }

    @Override
    public CompletableFuture<TransferResult> acceptTransfer(UUID recipient, UUID transferId) {
        return Sync.main(plugin, () -> {
            Player p = Bukkit.getPlayer(recipient);
            return new Object[]{ extractLimitGroups(p), p != null && p.hasPermission("valorialand.bypass.limits") };
        }).thenCompose(ctx -> transferService.acceptTransfer(recipient, transferId,
                (Set<String>) ctx[0], (Boolean) ctx[1],
                tx -> {
                    if (tx.landId() != null) refreshLandCache(tx.landId());
                }));
    }

    @Override
    public CompletableFuture<TransferResult> rejectTransfer(UUID recipient, UUID transferId) {
        return transferService.rejectTransfer(recipient, transferId);
    }

    @Override
    public CompletableFuture<TransferResult> cancelTransfer(UUID initiator, UUID transferId) {
        return transferService.cancelTransfer(initiator, transferId);
    }

    @Override
    public CompletableFuture<List<LandTransfer>> getIncomingTransfers(UUID recipient) {
        return transferService.getIncoming(recipient);
    }

    private CompletableFuture<TransferResult> transferContractDirect(UUID from, UUID to, String landId, String type) {
        String normId = landId.toLowerCase(Locale.ROOT);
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
                        update.setString(2, normId);
                        update.setString(3, from.toString());
                        if (update.executeUpdate() != 1) {
                            connection.rollback();
                            return new TransferResult(false, "transfer.rejected");
                        }
                    }
                    try (PreparedStatement clearMembers = connection.prepareStatement(
                            "DELETE FROM land_members WHERE land_id=?")) {
                        clearMembers.setString(1, normId);
                        clearMembers.executeUpdate();
                    }
                    connection.commit();
                    activeHolderCache.put(normId, to);
                    memberRoleCache.remove(normId);
                    Sync.main(plugin, () -> Bukkit.getPluginManager().callEvent(
                            new LandTransferEvent(from, to, normId)));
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
        if (location == null || location.getWorld() == null) return true;
        Optional<String> landOpt = spatialIndex.findAt(
                location.getWorld().getName(),
                location.getBlockX(), location.getBlockY(), location.getBlockZ());
        if (landOpt.isEmpty()) return true;
        String landId = landOpt.get();
        Land land = landSnapshot.get(landId);
        if (land == null) return true;
        Player online = Bukkit.getPlayer(player);
        boolean bypass = online != null && online.hasPermission("valorialand.bypass.protection");
        LandRole role = resolveRole(player, landId);
        return rolePermissionService.hasPermission(land.status(), land.lockPhase(), role, permission, bypass);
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
        return transactionService.repository().findById(transactionId).thenApply(opt -> opt.orElse(null));
    }

    @Override
    public CompletableFuture<Boolean> refund(UUID transactionId) {
        return transactionService.resolve(transactionId, TransactionService.ResolveAction.REFUND);
    }

    @Override
    public Set<String> getTypes() {
        return Collections.unmodifiableSet(landTypes);
    }

    @Override
    public CompletableFuture<Boolean> reload() {
        landTypes.clear();
        landTypes.addAll(Set.of("residential", "business", "farming", "industrial"));
        reloadConfigDerivedState();
        return CompletableFuture.completedFuture(blockRulesService.reloadSync());
    }

    private CompletableFuture<String> checkPreEventAndLimits(UUID playerId, Land land, boolean rental) {
        return Sync.main(plugin, () -> {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                if (rental) {
                    PreLandRentEvent event = new PreLandRentEvent(player, land.id());
                    Bukkit.getPluginManager().callEvent(event);
                    if (event.isCancelled()) return "general.no_permission";
                } else {
                    PreLandPurchaseEvent event = new PreLandPurchaseEvent(player, land.id());
                    Bukkit.getPluginManager().callEvent(event);
                    if (event.isCancelled()) return "general.no_permission";
                }
            }
            return new Object[]{ extractLimitGroups(player),
                    player != null && player.hasPermission("valorialand.bypass.limits") };
        }).thenCompose(obj -> {
            if (obj instanceof String err) return CompletableFuture.completedFuture(err);
            Object[] arr = (Object[]) obj;
            return limitService.checkAcquire(playerId, rental, land.type(), land.worldName(),
                            land.area(), (Set<String>) arr[0], (Boolean) arr[1])
                    .thenApply(check -> check.allowed() ? null : check.messageKey());
        });
    }

    private CompletableFuture<Boolean> firePreRenew(UUID playerId, String landId, int days) {
        return Sync.main(plugin, () -> {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null) return true;
            PreLandRenewEvent event = new PreLandRenewEvent(player, landId, days);
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled();
        });
    }

    private CompletableFuture<Boolean> firePrePermChange(UUID actor, UUID target, String landId, String role) {
        return Sync.main(plugin, () -> {
            PreLandPermissionChangeEvent event = new PreLandPermissionChangeEvent(actor, target, landId, role);
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled();
        });
    }

    private Set<String> extractLimitGroups(Player player) {
        if (player == null) return Set.of();
        Set<String> groups = new HashSet<>();
        for (var perm : player.getEffectivePermissions()) {
            if (perm.getValue() && perm.getPermission().startsWith("valorialand.limit.")) {
                groups.add(perm.getPermission().substring("valorialand.limit.".length()));
            }
        }
        return groups;
    }

    private static LandRole parseRole(String raw) {
        if (raw == null) return LandRole.MEMBER;
        try {
            return LandRole.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return LandRole.MEMBER;
        }
    }
}
