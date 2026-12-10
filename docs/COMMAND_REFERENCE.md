# Command Reference

## Player commands

Player commands require `valorialand.use` unless noted in plugin permissions.

| Command | Purpose |
|---|---|
| `/land help`, `/land version` | Show help or installed version. |
| `/land browse` | Open the land browser. |
| `/land list` or `/land mylands` | List lands relevant to the player. |
| `/land info <id>` | Show a land's details. |
| `/land rent <id>`, `/land renew <id>`, `/land buy <id>`, `/land abandon <id>` | Manage rental, renewal, purchase, or rental abandonment. |
| `/land members [id]` | List members on the selected land. |
| `/land add|trust|remove|untrust <player> [id]` | Manage a member or trusted player. |
| `/land role <player> <role> [id]` | Change a member's role. |
| `/land transfer <player> [id]` | Transfer an eligible rental or ownership. |
| `/land language [vi_VN|en_US|default]` | View or change the player's language. |

## Admin commands

All commands below require `valorialand.admin`.

| Command | Purpose |
|---|---|
| `/landadmin help`, `/landadmin status` | Show admin help or plugin/server status. |
| `/landadmin debug <id>` | Show the persisted WorldGuard mapping state, including missing/modified regions and unavailable worlds. |
| `/landadmin selection pos1|pos2|cancel`, `/landadmin create <id>` | Select a rectangle with native positions or the current WorldEdit selection, cancel it, and create a land. Legacy `/landadmin pos1` and `/landadmin pos2` aliases remain available. |
| `/landadmin tx list`, `/landadmin tx info <id>` | Inspect recent transactions and the journal for a transaction. Requires `valorialand.admin.tx`. |
| `/landadmin tx resolve <id> <refund|commit|release>` | Resolve an eligible `MANUAL_REVIEW` transaction; commit replays the persisted land operation when enough data exists. Requires `valorialand.admin.tx`. |
| `/landadmin blocks test <pattern>`, `/landadmin blocks explain <land> <action> <block> [player]` | Validate a pattern or show the effective decision with its `ruleSource` and `reason`. Requires `valorialand.admin.blockrules`. |
| `/landadmin blocks rules`, `/landadmin blocks list-groups` | Show global defaults and available built in/custom block groups. Requires `valorialand.admin.blockrules`. |
| `/landadmin blocks set <land> <pattern>`, `/landadmin blocks reset <land> <pattern>` | Add or remove a restrictive pattern across break, place, interact, and container actions for one land. Requires `valorialand.admin.blockrules`. |
| `/landadmin gui validate|reload`, `/landadmin gui open <menu> [player]`, `/landadmin gui export-default` | Validate GUI YAML, atomically reload it, open a menu, or export bundled defaults. Errors include the file and path. Requires `valorialand.admin.gui`. |
| `/landadmin setname <id> <name>`, `/landadmin setspawn <id>`, `/landadmin maintenance <id> <on|off>` | Change a land name, set its spawn at the command sender's location, or pause/restore it through maintenance status. |
| `/landadmin delete <id>`, `/landadmin reset <id>`, `/landadmin force-expire <id>` | Destructive land actions; require confirmation. |
| `/landadmin edit <id> <price|duration|deposit|type|enabled> <value>` | Update a land property. |
| `/landadmin setprice <id> <price> [rent|sale]` | Set rental or purchase price. |
| `/landadmin setduration <id> <days>`, `/landadmin setdeposit <id> <amount>` | Set default rental duration or deposit. |
| `/landadmin settype <id> <type>`, `/landadmin enable <id>`, `/landadmin disable <id>` | Change land type or availability. |
| `/landadmin info <id>`, `/landadmin list` | Inspect a land or list lands. |
| `/landadmin unlock <id>` | Unlock an eligible locked land. |
| `/landadmin transfer <id> <player>` | Transfer an eligible active contract; requires confirmation. |
| `/landadmin reload` | Reload validated configuration, messages, and menus. |
| `/landadmin backup` | Creates a versioned ZIP in `plugins/ValoriaLand/backups/`. `backup.keep-count` controls retention (default: 10). Current ZIP database snapshots support SQLite only. |
| `/landadmin restore <backup-file>` | Validates the archive and schema version, then requests `/landadmin confirm`. On confirmation, the plugin stops scheduled work, drains database tasks, creates a safety backup, restores the archive, and disables itself. Re-enable the plugin or restart the server before gameplay resumes. |
| `/landadmin export` | Writes JSON for lands, geometry, rentals, ownerships, transfers, members, transactions, land history, and audit entries under `plugins/ValoriaLand/exports/`. |
| `/landadmin confirm` | Confirms the sender's pending destructive action within 30 seconds. |

Audit and land-history rows older than `audit.retention-days` are removed once per day by a background task. The default is 365 days; `0` disables cleanup.
