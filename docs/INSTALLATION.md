# Installation

1. Run a Paper 1.21.4 or compatible server.
2. Install Java 21 or newer.
3. Copy the generated `ValoriaLand-<version>-<build-id>.jar` to `plugins/`.
4. Start the server once to generate configuration.
5. Configure `plugins/ValoriaLand/config.yml`.
6. Restart or run `/landadmin reload`.

## Player commands

The player commands are built into ValoriaLand and do not require Vault, WorldGuard, or another plugin:

GitHub build JAR names include the Actions run number and short commit hash:
`ValoriaLand-1.0.0-SNAPSHOT-build-<run-number>-<short-sha>.jar`.

```text
/land help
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

Operators can create and manage lands without WorldEdit or another land plugin:

```text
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
```

Select both corners in the same world before creating a land. The rectangle includes the selected X, Y, and Z block bounds. The default language can be changed in `config.yml`; players can return to it with `/land language default`.
