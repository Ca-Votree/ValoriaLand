# Architecture

ValoriaLand is split into seven Gradle modules:

- `valorialand-api`: public models, service interfaces, and provider registration
- `valorialand-core`: configuration, localization, geometry, rules, and business services
- `valorialand-platform`: Paper plugin bootstrap, commands, listeners, and scheduling
- `valorialand-gui`: inventory menus and GUI configuration
- `valorialand-integrations`: Vault, WorldGuard, WorldEdit, and PlaceholderAPI adapters
- `valorialand-storage`: database connection and persistence support
- `valorialand-test`: unit and integration tests

`ConfigManager` reads the bundled YAML defaults and installed files into candidates, adds missing default keys without replacing configured values, validates the main settings, then atomically replaces the runtime configuration map. A config version newer than the plugin supports is rejected; older configurations are backed up before the version is updated.

`MessageService` resolves `messages/custom/<locale>.yml` overrides before the selected locale, server default, and `en_US`. Missing translation keys are logged once and use a readable fallback instead of exposing the raw key. Player-provided placeholder values are escaped before MiniMessage parsing, and parsed components use a bounded cache.

`DatabaseManager` owns a two-thread daemon `DatabaseExecutor`; database futures are submitted to that pool and new work is rejected after shutdown begins. Shutdown waits up to five seconds for workers before interrupting them and closing the connection pool. `Sync.main` dispatches Vault and UI completion work to the server thread and refuses to execute after plugin disable. Periodic maintenance uses the managed database executor, while its Bukkit timer is cancelled during disable.

`Money`, `LandPricing`, `Land`, and `LandType` are immutable API models. Per-land price overrides are stored as nullable integer minor units in `land_pricing` (schema v2); legacy decimal prices are migrated to two-decimal minor units. `PricingService` resolves land override → land-type YAML default → global config fallback for API reads and rent/purchase transactions. `LandRepository` and `LandTypeRepository` provide asynchronous CRUD, bounded Caffeine caches, TTL expiry, and explicit invalidation. Land IDs are normalized to lowercase and SQLite has a case-insensitive unique index. Existing Vault operations convert to `double` only at the economy boundary.

WorldGuard calls are isolated in `WorldGuardRegionAdapter` and guarded to the server thread. `WorldGuardLandService` stores `land_id → region_id` ownership in schema v4, reserves names before creation, refuses external collisions, synchronizes domains/whitelisted flags, and fingerprints mapped region state so startup/periodic reconciliation and `/landadmin debug <id>` can report missing, modified, unavailable, or orphaned mappings. World unload is a runtime-only unavailable marker. Land creation/deletion transaction wiring is part of the subsequent land workflow task; live Paper/WorldGuard behavior has not been exercised in this environment.

`BackupManager` writes versioned ZIP snapshots, excludes its own backup directory, rejects path traversal, and restores through a staging directory. SQLite backups checkpoint WAL while holding the single-connection pool; restore drains database work, takes an automatic safety snapshot, closes the pool, applies the archive, and disables the plugin so stale runtime state cannot continue. A daily retention scheduler removes old `land_history` and `audit_log` rows. JSON export includes land, geometry, contract, member, transaction, history, and audit records. ZIP backup creation explicitly rejects MySQL because a live server-side database cannot be snapshotted by copying plugin files.

The module boundaries are not yet fully aligned with the target design: `valorialand-core` still imports Bukkit APIs and depends on concrete storage and integration modules. The platform bootstrap also initializes application services rather than only logging. These remain architectural work, not completed acceptance criteria.
