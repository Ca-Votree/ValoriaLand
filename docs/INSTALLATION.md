# Installation

1. Run a Paper 26.2 or compatible server with Java 25 or newer.
2. Install WorldGuard, WorldEdit, and Vault. These are hard dependencies declared by ValoriaLand.
3. If `economy.provider` is `VAULT` (the default), install an economy plugin that registers a Vault Economy service. Without one, ValoriaLand disables itself at startup. Set `economy.provider: NONE` to run without charging players; the Vault plugin itself remains a hard dependency.
4. Copy the generated `ValoriaLand-<version>-<build-id>.jar` to `plugins/`.
5. Start the server once to generate configuration.
6. Configure `plugins/ValoriaLand/config.yml`.
7. Restart or run `/landadmin reload`.

## Land pricing and WorldGuard region diagnostics

The global fallback prices are `pricing.global-rental-price` and `pricing.global-sale-price` in `config.yml` (both default to zero). A land type's defaults are `rental.default-price` and `ownership.price` in `land-types/<type>.yml`; a per-land admin price overrides those defaults. Prices must be non-negative and no more precise than two decimal places.

Land type `protection.flags` may define WorldGuard state flags. Values are `allow` or `deny`; only `mob-spawning`, `pvp`, `tnt`, `creeper-explosion`, `fire-spread`, `lava-flow`, `enderpearl`, and `entry` are accepted. The bundled type files leave this map empty, so the WorldGuard defaults remain unchanged unless an administrator opts in. `/landadmin debug <id>` reports whether a saved mapping is present, missing, modified outside ValoriaLand, or unavailable because its world is unloaded/orphaned. It never removes an external region.

Live-server verification (not run in this environment): install the built plugin with the verified Paper, WorldGuard 7.0.19, and WorldEdit 7.4.6 versions; create a test land through the land workflow once its region-sync transaction is enabled; verify that its mapped WorldGuard region has matching bounds/domains/flags; restart and verify the mapping survives; remove or edit the mapped region externally and confirm `/landadmin debug <id>` and the periodic log report the discrepancy without deleting unrelated regions; unload/reload its world and confirm debug reports unavailable then reconciles on load.

## Player commands

Player commands are built into ValoriaLand, but the plugin still requires WorldGuard, WorldEdit, and Vault to load:

GitHub build JAR names include the Actions run number and short commit hash:
`ValoriaLand-2.0.0-SNAPSHOT-build-<run-number>-<short-sha>.jar`.

```text
/land help
/land version
/land browse
/land info <id>
/land rent <id>
/land renew <id>
/land buy <id>
/land abandon <id>
/land list
/land members [id]
/land add|remove|trust|untrust <player> [id]
/land role <player> <MEMBER|TRUSTED|VISITOR> [id]
/land transfer <player> [id]
/land language [vi_VN|en_US|default]
```

Member-management and transfer commands act on a land the player owns or rents. If the player has multiple lands, include its ID. Member and transfer targets must be online. Transfers happen immediately; abandoning a land releases it for others.

## Inventory GUI, economy, and land notices

`/land browse` opens the inventory menu. Edit `plugins/ValoriaLand/gui/menu.yml` to change the title, size, item slots, materials, names, lore, and detail-menu buttons. The `localized.vi_VN` section customizes Vietnamese labels. Apply menu changes with `/landadmin reload`.

Choose the transaction provider in `plugins/ValoriaLand/config.yml`:

```yaml
economy:
  provider: VAULT # VAULT or NONE
```

`VAULT` requires Vault and a registered Vault Economy provider. If either is missing, rent, renew, and purchase transactions are blocked; they do not silently become free. `NONE` explicitly disables charges and makes those actions free.

Set display names by land ID in the same config:

```yaml
land-names:
  plot_alpha: "North Garden"
```

Configure visitor/owner notifications with `land-notices.enabled` and `land-notices.notify-owner`. Edit the `land.entered`, `land.exited`, `land.owner_entered`, and `land.owner_exited` templates in `messages/vi_VN.yml` or `messages/en_US.yml`. Available placeholders are `{land}`, `{owner}`, and `{player}`. Region names and ownership are refreshed periodically and on `/landadmin reload`.

## Administration commands

Operators select land corners with ValoriaLand's native commands; WorldEdit is still a hard dependency for the plugin to load:

```text
/landadmin help
/landadmin status
/landadmin pos1
/landadmin pos2
/landadmin create <id>
/landadmin info <id>
/landadmin list
/landadmin setprice <id> <price> [rent|sale]
/landadmin setduration <id> <days>
/landadmin setdeposit <id> <amount>
/landadmin settype <id> <type>
/landadmin enable|disable <id>
/landadmin edit <id> [price|duration|deposit|type|enabled] <value>
/landadmin transfer <id> <player>
/landadmin force-expire|unlock|reset|delete <id>
/landadmin reload
/landadmin backup
/landadmin export
/landadmin restore <backup-file>
/landadmin confirm
```

Delete, reset, force-expire, and admin transfer require `/landadmin confirm` within 30 seconds. Select both corners in the same world before creating a land. The rectangle includes the selected X, Y, and Z block bounds. The default language can be changed in `config.yml`; players can return to it with `/land language default`.

Backups are stored under `plugins/ValoriaLand/backups/`; `backup.keep-count` controls how many are retained. Restore requires `/landadmin confirm`, creates an automatic pre-restore backup, checks the schema version, and disables the plugin after applying the archive. Re-enable the plugin or restart the server before continuing gameplay. ZIP database backups currently support SQLite; `/landadmin backup` reports an error for MySQL rather than creating an incomplete backup. `/landadmin export` writes portable land JSON to `plugins/ValoriaLand/exports/`. Audit and land-history rows older than `audit.retention-days` (default 365) are purged by a daily background task; set it to `0` to disable cleanup.
